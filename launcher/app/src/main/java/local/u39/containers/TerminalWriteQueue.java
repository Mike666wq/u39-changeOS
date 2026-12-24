package local.u39.containers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * v6.0.2 Per-session single-threaded ordered byte write queue with bounded capacity & backpressure.
 * Replaces unbounded Executors.newCachedThreadPool() writes so chunks and keystrokes
 * for a given terminal connection are strictly serialized in FIFO order and report real write completion.
 */
final class TerminalWriteQueue {
    static final int DEFAULT_CAPACITY = 256;

    interface ByteSink {
        boolean isClosed();
        void writeAll(byte[] data) throws IOException;
    }

    enum WriteStatus {
        QUEUED,
        SENDING,
        WRITTEN,
        CANCELLED,
        FAILED,
        CLOSED
    }

    static final class WriteResult {
        final WriteStatus status;
        final int bytesWritten;
        final String error;

        WriteResult(WriteStatus status, int bytesWritten, String error) {
            this.status = status;
            this.bytesWritten = bytesWritten;
            this.error = error == null ? "" : error;
        }

        boolean isWritten() {
            return status == WriteStatus.WRITTEN;
        }
    }

    private static final class WriteTask {
        final byte[] data;
        final CountDownLatch done = new CountDownLatch(1);
        volatile WriteResult result;

        WriteTask(byte[] data) {
            this.data = data;
        }

        void complete(WriteResult r) {
            this.result = r;
            done.countDown();
        }
    }

    private final int sessionId;
    private final long generation;
    private final String environmentIdentity;
    private final boolean privilegedRoot;
    private final ByteSink sink;
    private final ArrayBlockingQueue<WriteTask> queue;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Thread worker;

    TerminalWriteQueue(int sessionId, long generation, String environmentIdentity,
                       boolean privilegedRoot, ByteSink sink) {
        this(sessionId, generation, environmentIdentity, privilegedRoot, sink, DEFAULT_CAPACITY);
    }

    TerminalWriteQueue(int sessionId, long generation, String environmentIdentity,
                       boolean privilegedRoot, ByteSink sink, int capacity) {
        this.sessionId = sessionId;
        this.generation = generation;
        this.environmentIdentity = environmentIdentity == null ? "" : environmentIdentity;
        this.privilegedRoot = privilegedRoot;
        this.sink = sink;
        this.queue = new ArrayBlockingQueue<>(Math.max(8, capacity));
        this.worker = new Thread(this::runLoop, "u39-tty-writer-" + sessionId + "-g" + generation);
        this.worker.setDaemon(true);
        this.worker.start();
    }

    int getSessionId() { return sessionId; }
    long getGeneration() { return generation; }
    String getEnvironmentIdentity() { return environmentIdentity; }
    boolean isPrivilegedRoot() { return privilegedRoot; }
    int pendingCount() { return queue.size(); }

    boolean isClosed() {
        return closed.get() || sink == null || sink.isClosed();
    }

    WriteResult writeBlocking(byte[] data, long timeoutMs) {
        if (data == null || data.length == 0) {
            return new WriteResult(WriteStatus.WRITTEN, 0, "");
        }
        if (isClosed()) {
            return new WriteResult(WriteStatus.CLOSED, 0, "终端连接已关闭");
        }
        WriteTask task = new WriteTask(data);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(100L, timeoutMs));
        try {
            long offerWait = Math.max(100L, timeoutMs);
            if (!queue.offer(task, offerWait, TimeUnit.MILLISECONDS)) {
                return new WriteResult(WriteStatus.FAILED, 0, "写入队列背压超时");
            }
            if (closed.get()) {
                queue.remove(task);
                return new WriteResult(WriteStatus.CLOSED, 0, "终端连接已关闭");
            }
            long remainNs = deadline - System.nanoTime();
            if (remainNs <= 0L) remainNs = TimeUnit.MILLISECONDS.toNanos(500L);
            if (!task.done.await(remainNs, TimeUnit.NANOSECONDS)) {
                return new WriteResult(WriteStatus.FAILED, 0, "写入底层 PTY 超时");
            }
            return task.result != null ? task.result : new WriteResult(WriteStatus.FAILED, 0, "未知写入状态");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            queue.remove(task);
            return new WriteResult(WriteStatus.CANCELLED, 0, "写入被中断");
        }
    }

    boolean enqueueAsync(String text) {
        if (text == null || text.isEmpty() || isClosed()) return false;
        return queue.offer(new WriteTask(text.getBytes(StandardCharsets.UTF_8)));
    }

    private void runLoop() {
        try {
            while (!closed.get()) {
                WriteTask task = queue.take();
                if (closed.get() || sink == null || sink.isClosed()) {
                    task.complete(new WriteResult(WriteStatus.CLOSED, 0, "终端连接已关闭"));
                    close();
                    break;
                }
                try {
                    sink.writeAll(task.data);
                    task.complete(new WriteResult(WriteStatus.WRITTEN, task.data.length, ""));
                } catch (IOException e) {
                    String msg = e.getMessage() == null ? "Broken pipe / IO 错误" : e.getMessage();
                    task.complete(new WriteResult(WriteStatus.FAILED, 0, msg));
                    close();
                    break;
                } catch (RuntimeException e) {
                    task.complete(new WriteResult(WriteStatus.FAILED, 0, e.getMessage()));
                    close();
                    break;
                }
            }
        } catch (InterruptedException ignored) {
            // Shutdown requested
        } finally {
            drainPendingAsClosed();
        }
    }

    void close() {
        if (closed.compareAndSet(false, true)) {
            worker.interrupt();
            drainPendingAsClosed();
        }
    }

    private void drainPendingAsClosed() {
        List<WriteTask> remaining = new ArrayList<>();
        queue.drainTo(remaining);
        for (WriteTask t : remaining) {
            t.complete(new WriteResult(WriteStatus.CLOSED, 0, "会话关闭，取消未发送内容"));
        }
    }
}

package local.u39.containers;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * v6.0.2 Target-Locked Terminal Paste Job Controller (pure Java, zero Android dependencies).
 */
final class TerminalPasteController {
    private static final AtomicLong JOB_SEQ = new AtomicLong(1L);
    static final byte[] BRACKET_START = "\u001b[200~".getBytes(StandardCharsets.UTF_8);
    static final byte[] BRACKET_END = "\u001b[201~".getBytes(StandardCharsets.UTF_8);
    static final int IME_PASTE_CHAR_THRESHOLD = 16;
    static final int IME_PASTE_BYTE_THRESHOLD = 64;

    enum PasteStatus {
        QUEUED("排队中"),
        SENDING("写入中"),
        WRITTEN("已写入 PTY"),
        CANCELLED("已取消"),
        FAILED("写入失败"),
        PARTIAL("部分写入");

        final String label;
        PasteStatus(String label) { this.label = label; }
    }

    static final class TargetBinding {
        final int sessionId;
        final long connectionGeneration;
        final String sessionTitle;
        final String environmentIdentity;
        final boolean privilegedRoot;
        final boolean bracketedPasteEnabled;
        final TerminalWriteQueue writeQueue;

        TargetBinding(int sessionId, long connectionGeneration, String sessionTitle,
                      String environmentIdentity, boolean privilegedRoot,
                      boolean bracketedPasteEnabled, TerminalWriteQueue writeQueue) {
            this.sessionId = sessionId;
            this.connectionGeneration = connectionGeneration;
            this.sessionTitle = sessionTitle == null ? ("#" + sessionId) : sessionTitle;
            this.environmentIdentity = environmentIdentity == null ? "未知终端" : environmentIdentity;
            this.privilegedRoot = privilegedRoot;
            this.bracketedPasteEnabled = bracketedPasteEnabled;
            this.writeQueue = writeQueue;
        }

        String displayLabel() {
            return sessionTitle + " [" + environmentIdentity + (privilegedRoot ? " · 高权限" : "") + "]";
        }
    }

    static final class PasteRiskInfo {
        final int charCount;
        final int utf8Bytes;
        final int lineCount;
        final boolean hasNewlines;
        final boolean hasCarriageReturn;
        final boolean hasControlChars;
        final boolean hasEscapeSequences;
        final boolean needsConfirmation;

        PasteRiskInfo(int charCount, int utf8Bytes, int lineCount,
                      boolean hasNewlines, boolean hasCarriageReturn,
                      boolean hasControlChars, boolean hasEscapeSequences,
                      boolean needsConfirmation) {
            this.charCount = charCount;
            this.utf8Bytes = utf8Bytes;
            this.lineCount = lineCount;
            this.hasNewlines = hasNewlines;
            this.hasCarriageReturn = hasCarriageReturn;
            this.hasControlChars = hasControlChars;
            this.hasEscapeSequences = hasEscapeSequences;
            this.needsConfirmation = needsConfirmation;
        }

        String riskSummary() {
            List<String> tags = new ArrayList<>();
            if (hasNewlines) tags.add("包含换行符（多行）");
            if (hasCarriageReturn) tags.add("包含回车符 (CR)");
            if (hasEscapeSequences) tags.add("包含终端转义序列 (ESC)");
            if (hasControlChars) tags.add("包含控制字符");
            if (utf8Bytes > TerminalSessionManager.PASTE_CONFIRM_BYTES) tags.add("超过 1024 字节");
            return tags.isEmpty() ? "单行普通文本" : String.join(" · ", tags);
        }
    }

    interface ProgressListener {
        void onProgress(PasteJob job);
    }

    static final class PasteJob {
        final String jobId;
        final List<Integer> targetSessionIds;
        final Map<Integer, Long> targetConnectionGeneration;
        final List<String> targetEnvironments;
        final List<TargetBinding> lockedTargets;
        final List<String> chunks;
        final int totalBytes;
        final int totalChunks;
        final int lineCount;
        final long startedAt;

        volatile int sentBytes;
        volatile int completedChunks;
        volatile PasteStatus status;
        volatile String cancelReason = "";
        volatile String error = "";
        volatile boolean cancelled;

        final Map<Integer, Integer> perTargetBytesWritten = new ConcurrentHashMap<>();
        final Map<Integer, PasteStatus> perTargetStatus = new ConcurrentHashMap<>();

        PasteJob(String jobId, List<TargetBinding> lockedTargets, List<String> chunks,
                 int totalBytes, int lineCount, long startedAt) {
            this.jobId = jobId;
            this.lockedTargets = Collections.unmodifiableList(new ArrayList<>(lockedTargets));
            List<Integer> ids = new ArrayList<>();
            Map<Integer, Long> gens = new LinkedHashMap<>();
            List<String> envs = new ArrayList<>();
            for (TargetBinding tb : this.lockedTargets) {
                ids.add(tb.sessionId);
                gens.put(tb.sessionId, tb.connectionGeneration);
                envs.add(tb.environmentIdentity);
                perTargetBytesWritten.put(tb.sessionId, 0);
                perTargetStatus.put(tb.sessionId, PasteStatus.QUEUED);
            }
            this.targetSessionIds = Collections.unmodifiableList(ids);
            this.targetConnectionGeneration = Collections.unmodifiableMap(gens);
            this.targetEnvironments = Collections.unmodifiableList(envs);
            this.chunks = Collections.unmodifiableList(new ArrayList<>(chunks));
            this.totalBytes = totalBytes;
            this.totalChunks = this.chunks.size();
            this.lineCount = lineCount;
            this.startedAt = startedAt;
            this.status = PasteStatus.QUEUED;
        }

        void cancel(String reason) {
            this.cancelled = true;
            if (this.cancelReason == null || this.cancelReason.isEmpty()) {
                this.cancelReason = (reason == null || reason.isEmpty()) ? "用户取消" : reason;
            }
        }

        boolean includesPrivilegedRoot() {
            for (TargetBinding tb : lockedTargets) {
                if (tb.privilegedRoot) return true;
            }
            return false;
        }

        String targetSummary() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < lockedTargets.size(); i++) {
                if (i > 0) sb.append(" + ");
                sb.append(lockedTargets.get(i).displayLabel());
            }
            return sb.toString();
        }
    }

    static PasteRiskInfo inspectText(String text) {
        if (text == null || text.isEmpty()) {
            return new PasteRiskInfo(0, 0, 0, false, false, false, false, false);
        }
        int utf8Bytes = text.getBytes(StandardCharsets.UTF_8).length;
        boolean hasLf = false, hasCr = false, hasCtrl = false, hasEsc = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') hasLf = true;
            else if (c == '\r') hasCr = true;
            else if (c == '\u001b') { hasEsc = true; hasCtrl = true; }
            else if ((c < 0x20 && c != '\t') || c == 0x7f) hasCtrl = true;
        }
        int lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1).length;
        boolean confirm = hasLf || hasCr || hasEsc || hasCtrl
                || utf8Bytes > TerminalSessionManager.PASTE_CONFIRM_BYTES;
        return new PasteRiskInfo(text.length(), utf8Bytes, lines, hasLf, hasCr, hasCtrl, hasEsc, confirm);
    }

    static boolean shouldInterceptImeCommit(String text) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r' || c == '\u001b') return true;
        }
        if (text.length() > IME_PASTE_CHAR_THRESHOLD) return true;
        return text.getBytes(StandardCharsets.UTF_8).length > IME_PASTE_BYTE_THRESHOLD;
    }

    static PasteJob createJob(String text, List<TargetBinding> lockedTargets, int chunkBytes) {
        if (text == null || text.isEmpty() || lockedTargets == null || lockedTargets.isEmpty()) {
            return null;
        }
        PasteRiskInfo risk = inspectText(text);
        List<String> chunks = TerminalSessionManager.splitPasteChunks(text, chunkBytes);
        String id = "paste-" + JOB_SEQ.getAndIncrement();
        return new PasteJob(id, lockedTargets, chunks, risk.utf8Bytes, risk.lineCount, System.currentTimeMillis());
    }

    static PasteJob executeJobSync(PasteJob job, long perChunkTimeoutMs, ProgressListener listener) {
        if (job == null) return null;
        job.status = PasteStatus.SENDING;
        if (listener != null) listener.onProgress(job);

        boolean[] targetAlive = new boolean[job.lockedTargets.size()];
        boolean[] bracketOpened = new boolean[job.lockedTargets.size()];
        int aliveCount = 0;
        for (int t = 0; t < job.lockedTargets.size(); t++) {
            TargetBinding tb = job.lockedTargets.get(t);
            if (tb.writeQueue == null || tb.writeQueue.isClosed()
                    || tb.writeQueue.getGeneration() != tb.connectionGeneration) {
                job.perTargetStatus.put(tb.sessionId, PasteStatus.FAILED);
                appendError(job, tb.sessionTitle + " 连接已失效或代次变更");
                targetAlive[t] = false;
            } else {
                job.perTargetStatus.put(tb.sessionId, PasteStatus.SENDING);
                targetAlive[t] = true;
                aliveCount++;
                if (tb.bracketedPasteEnabled) {
                    TerminalWriteQueue.WriteResult br = tb.writeQueue.writeBlocking(BRACKET_START, perChunkTimeoutMs);
                    if (!br.isWritten()) {
                        targetAlive[t] = false;
                        aliveCount--;
                        job.perTargetStatus.put(tb.sessionId, PasteStatus.FAILED);
                        appendError(job, tb.sessionTitle + " 写入 Bracketed Paste 起始边界失败: " + br.error);
                    } else {
                        bracketOpened[t] = true;
                    }
                }
            }
        }

        if (aliveCount == 0) {
            job.status = PasteStatus.FAILED;
            if (listener != null) listener.onProgress(job);
            return job;
        }

        int maxTargetWritten = 0;
        for (int ci = 0; ci < job.chunks.size(); ci++) {
            if (job.cancelled) break;
            byte[] payload = job.chunks.get(ci).getBytes(StandardCharsets.UTF_8);
            int roundAlive = 0;
            for (int t = 0; t < job.lockedTargets.size(); t++) {
                if (!targetAlive[t]) continue;
                TargetBinding tb = job.lockedTargets.get(t);
                if (tb.writeQueue.isClosed() || tb.writeQueue.getGeneration() != tb.connectionGeneration) {
                    targetAlive[t] = false;
                    int prev = job.perTargetBytesWritten.getOrDefault(tb.sessionId, 0);
                    job.perTargetStatus.put(tb.sessionId, prev > 0 ? PasteStatus.PARTIAL : PasteStatus.FAILED);
                    appendError(job, tb.sessionTitle + " 在粘贴过程中断开或重连，已停止向该目标发送");
                    continue;
                }
                TerminalWriteQueue.WriteResult wr = tb.writeQueue.writeBlocking(payload, perChunkTimeoutMs);
                if (wr.isWritten()) {
                    int nowWritten = job.perTargetBytesWritten.getOrDefault(tb.sessionId, 0) + wr.bytesWritten;
                    job.perTargetBytesWritten.put(tb.sessionId, nowWritten);
                    if (nowWritten > maxTargetWritten) maxTargetWritten = nowWritten;
                    roundAlive++;
                } else {
                    targetAlive[t] = false;
                    int prev = job.perTargetBytesWritten.getOrDefault(tb.sessionId, 0);
                    job.perTargetStatus.put(tb.sessionId, prev > 0 ? PasteStatus.PARTIAL : PasteStatus.FAILED);
                    appendError(job, tb.sessionTitle + " 写入失败: " + wr.error);
                }
            }
            if (roundAlive > 0) {
                job.completedChunks = ci + 1;
                job.sentBytes = maxTargetWritten;
                if (listener != null) listener.onProgress(job);
            } else {
                break;
            }
        }

        for (int t = 0; t < job.lockedTargets.size(); t++) {
            TargetBinding tb = job.lockedTargets.get(t);
            if (bracketOpened[t] && targetAlive[t]
                    && !tb.writeQueue.isClosed()
                    && tb.writeQueue.getGeneration() == tb.connectionGeneration) {
                TerminalWriteQueue.WriteResult endRes = tb.writeQueue.writeBlocking(BRACKET_END, perChunkTimeoutMs);
                if (!endRes.isWritten()) {
                    targetAlive[t] = false;
                    appendError(job, tb.sessionTitle + " 写入 Bracketed Paste 结束边界失败");
                }
            }
        }

        int writtenTargets = 0, failedTargets = 0, partialTargets = 0, cancelledTargets = 0;
        for (int t = 0; t < job.lockedTargets.size(); t++) {
            TargetBinding tb = job.lockedTargets.get(t);
            int bytes = job.perTargetBytesWritten.getOrDefault(tb.sessionId, 0);
            PasteStatus cur = job.perTargetStatus.get(tb.sessionId);
            if (job.cancelled) {
                if (bytes >= job.totalBytes && targetAlive[t]) {
                    job.perTargetStatus.put(tb.sessionId, PasteStatus.WRITTEN);
                    writtenTargets++;
                } else if (bytes > 0) {
                    job.perTargetStatus.put(tb.sessionId, PasteStatus.PARTIAL);
                    partialTargets++;
                } else {
                    job.perTargetStatus.put(tb.sessionId, PasteStatus.CANCELLED);
                    cancelledTargets++;
                }
            } else if (targetAlive[t] && bytes >= job.totalBytes) {
                job.perTargetStatus.put(tb.sessionId, PasteStatus.WRITTEN);
                writtenTargets++;
            } else if (bytes > 0) {
                job.perTargetStatus.put(tb.sessionId, PasteStatus.PARTIAL);
                partialTargets++;
            } else {
                job.perTargetStatus.put(tb.sessionId, cur == PasteStatus.CANCELLED ? PasteStatus.CANCELLED : PasteStatus.FAILED);
                failedTargets++;
            }
        }

        if (writtenTargets == job.lockedTargets.size()) {
            job.status = PasteStatus.WRITTEN;
        } else if (job.cancelled && writtenTargets == 0 && partialTargets == 0) {
            job.status = PasteStatus.CANCELLED;
        } else if (writtenTargets > 0 || partialTargets > 0) {
            job.status = PasteStatus.PARTIAL;
        } else if (cancelledTargets > 0 && failedTargets == 0) {
            job.status = PasteStatus.CANCELLED;
        } else {
            job.status = PasteStatus.FAILED;
        }
        if (listener != null) listener.onProgress(job);
        return job;
    }

    private static void appendError(PasteJob job, String msg) {
        if (msg == null || msg.isEmpty()) return;
        if (job.error == null || job.error.isEmpty()) job.error = msg;
        else job.error = job.error + "；" + msg;
    }
}

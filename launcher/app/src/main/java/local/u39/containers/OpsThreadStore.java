package local.u39.containers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * v10.1.0 Pure-Java Persistent Thread Store for Ops Agent (Alma threads parity).
 * - Zero Android dependencies (uses MiniJson).
 * - Stores thread metadata in <home>/ops_threads/index.json and each thread in <id>.json.
 * - Caps at 30 threads, 80 UI entries, and 36 LLM messages per thread.
 */
final class OpsThreadStore {
    static final int MAX_THREADS = 30;
    static final int MAX_UI_ENTRIES = 80;
    static final int MAX_LLM_HISTORY = 36;

    static final class ThreadSummary {
        final String id;
        final String title;
        final long updatedAtMs;
        final String activeNodeName;
        final int messageCount;

        ThreadSummary(String id, String title, long updatedAtMs, String activeNodeName, int messageCount) {
            this.id = id == null ? "" : id;
            this.title = (title == null || title.trim().isEmpty()) ? "新对话" : title.trim();
            this.updatedAtMs = updatedAtMs;
            this.activeNodeName = activeNodeName == null ? "" : activeNodeName;
            this.messageCount = Math.max(0, messageCount);
        }
    }

    static final class UiEntry {
        final String kind; // USER | ASSISTANT | REASONING | TOOL | ERROR
        final String text;
        final String meta;
        final long tsMs;

        UiEntry(String kind, String text, String meta, long tsMs) {
            this.kind = kind == null ? "ASSISTANT" : kind;
            this.text = text == null ? "" : text;
            this.meta = meta == null ? "" : meta;
            this.tsMs = tsMs;
        }
    }

    static final class ThreadData {
        final ThreadSummary summary;
        final List<UiEntry> uiEntries;
        final List<OpsLlmClient.LlmMessage> llmHistory;

        ThreadData(ThreadSummary summary, List<UiEntry> uiEntries, List<OpsLlmClient.LlmMessage> llmHistory) {
            this.summary = summary;
            this.uiEntries = uiEntries == null ? new ArrayList<UiEntry>() : new ArrayList<>(uiEntries);
            this.llmHistory = llmHistory == null ? new ArrayList<OpsLlmClient.LlmMessage>() : new ArrayList<>(llmHistory);
        }
    }

    private final File dir;
    private final File indexFile;

    OpsThreadStore(File homeDir) {
        this.dir = new File(homeDir, "ops_threads");
        this.indexFile = new File(this.dir, "index.json");
    }

    static String deriveTitle(String firstPrompt) {
        if (firstPrompt == null || firstPrompt.trim().isEmpty()) return "新对话";
        String s = firstPrompt.trim().replaceAll("\\s+", " ");
        return s.length() <= 22 ? s : (s.substring(0, 22) + "…");
    }

    synchronized ThreadData createThread(String activeNodeName) {
        String id = "t_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 6);
        ThreadSummary sum = new ThreadSummary(id, "新对话", System.currentTimeMillis(), activeNodeName, 0);
        return new ThreadData(sum, new ArrayList<UiEntry>(), new ArrayList<OpsLlmClient.LlmMessage>());
    }

    synchronized List<ThreadSummary> listThreads() {
        if (!indexFile.isFile()) return Collections.emptyList();
        try {
            String raw = new String(Files.readAllBytes(indexFile.toPath()), StandardCharsets.UTF_8);
            Object parsed = MiniJson.parse(raw);
            if (!(parsed instanceof List)) return Collections.emptyList();
            List<?> arr = (List<?>) parsed;
            List<ThreadSummary> out = new ArrayList<>();
            for (Object item : arr) {
                if (!(item instanceof Map)) continue;
                @SuppressWarnings("unchecked")
                Map<String, Object> m = (Map<String, Object>) item;
                String id = MiniJson.optString(m, "id", "");
                if (id.isEmpty()) continue;
                long ts = 0L;
                Object rawTs = m.get("updatedAtMs");
                if (rawTs instanceof Number) ts = ((Number) rawTs).longValue();
                out.add(new ThreadSummary(
                        id,
                        MiniJson.optString(m, "title", "新对话"),
                        ts,
                        MiniJson.optString(m, "activeNodeName", ""),
                        MiniJson.optInt(m, "messageCount", 0)));
            }
            out.sort((a, b) -> Long.compare(b.updatedAtMs, a.updatedAtMs));
            return out;
        } catch (Exception ex) {
            return Collections.emptyList();
        }
    }

    synchronized ThreadData loadThread(String id) {
        if (!isSafeId(id)) return null;
        File tf = new File(dir, id + ".json");
        if (!tf.isFile()) return null;
        try {
            String raw = new String(Files.readAllBytes(tf.toPath()), StandardCharsets.UTF_8);
            Map<String, Object> root = MiniJson.parseObject(raw);
            long ts = 0L;
            Object rawTs = root.get("updatedAtMs");
            if (rawTs instanceof Number) ts = ((Number) rawTs).longValue();
            ThreadSummary sum = new ThreadSummary(
                    id,
                    MiniJson.optString(root, "title", "新对话"),
                    ts,
                    MiniJson.optString(root, "activeNodeName", ""),
                    MiniJson.optInt(root, "messageCount", 0));

            List<UiEntry> uiList = new ArrayList<>();
            List<Object> uiArr = MiniJson.optArray(root, "uiEntries");
            if (uiArr != null) {
                for (Object item : uiArr) {
                    if (!(item instanceof Map)) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) item;
                    long ets = m.get("tsMs") instanceof Number ? ((Number) m.get("tsMs")).longValue() : 0L;
                    uiList.add(new UiEntry(
                            MiniJson.optString(m, "kind", "ASSISTANT"),
                            MiniJson.optString(m, "text", ""),
                            MiniJson.optString(m, "meta", ""),
                            ets));
                }
            }

            List<OpsLlmClient.LlmMessage> hist = new ArrayList<>();
            List<Object> histArr = MiniJson.optArray(root, "llmHistory");
            if (histArr != null) {
                for (Object item : histArr) {
                    if (!(item instanceof Map)) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) item;
                    String role = MiniJson.optString(m, "role", "user");
                    String content = MiniJson.optString(m, "content", "");
                    String tcId = MiniJson.optString(m, "tool_call_id", "");
                    String tcName = MiniJson.optString(m, "name", "");
                    List<OpsLlmClient.ToolCall> calls = new ArrayList<>();
                    List<Object> tcArr = MiniJson.optArray(m, "tool_calls");
                    if (tcArr != null) {
                        for (Object rawTc : tcArr) {
                            if (!(rawTc instanceof Map)) continue;
                            @SuppressWarnings("unchecked")
                            Map<String, Object> tcm = (Map<String, Object>) rawTc;
                            Map<String, Object> fn = MiniJson.optObject(tcm, "function");
                            if (fn == null) continue;
                            calls.add(new OpsLlmClient.ToolCall(
                                    MiniJson.optString(tcm, "id", ""),
                                    MiniJson.optString(fn, "name", ""),
                                    MiniJson.optString(fn, "arguments", "{}")));
                        }
                    }
                    hist.add(new OpsLlmClient.LlmMessage(role, content, calls, tcId, tcName));
                }
            }
            return new ThreadData(sum, uiList, hist);
        } catch (Exception ex) {
            return null;
        }
    }

    synchronized void saveThread(ThreadData data) {
        if (data == null || data.summary == null || !isSafeId(data.summary.id)) return;
        try {
            if (!dir.exists()) dir.mkdirs();
            List<UiEntry> uiTrim = data.uiEntries;
            if (uiTrim.size() > MAX_UI_ENTRIES) {
                uiTrim = new ArrayList<>(uiTrim.subList(uiTrim.size() - MAX_UI_ENTRIES, uiTrim.size()));
            }
            List<OpsLlmClient.LlmMessage> histTrim = data.llmHistory;
            if (histTrim.size() > MAX_LLM_HISTORY) {
                histTrim = new ArrayList<>(histTrim.subList(histTrim.size() - MAX_LLM_HISTORY, histTrim.size()));
            }
            while (!histTrim.isEmpty() && !"user".equals(histTrim.get(0).role)) {
                histTrim.remove(0);
            }

            List<Object> uiJson = new ArrayList<>();
            for (UiEntry e : uiTrim) {
                uiJson.add(MiniJson.obj("kind", e.kind, "text", e.text, "meta", e.meta, "tsMs", e.tsMs));
            }
            List<Object> histJson = new ArrayList<>();
            for (OpsLlmClient.LlmMessage m : histTrim) {
                histJson.add(m.toMap());
            }

            String title = data.summary.title;
            if ("新对话".equals(title)) {
                for (UiEntry e : uiTrim) {
                    if ("USER".equals(e.kind) && !e.text.trim().isEmpty()) {
                        title = deriveTitle(e.text);
                        break;
                    }
                }
            }

            long now = System.currentTimeMillis();
            int msgCount = 0;
            for (UiEntry e : uiTrim) {
                if ("USER".equals(e.kind) || "ASSISTANT".equals(e.kind)) msgCount++;
            }

            Map<String, Object> doc = new LinkedHashMap<>();
            doc.put("id", data.summary.id);
            doc.put("title", title);
            doc.put("updatedAtMs", now);
            doc.put("activeNodeName", data.summary.activeNodeName);
            doc.put("messageCount", msgCount);
            doc.put("uiEntries", uiJson);
            doc.put("llmHistory", histJson);

            File tf = new File(dir, data.summary.id + ".json");
            Files.write(tf.toPath(), MiniJson.stringify(doc).getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);

            List<ThreadSummary> idx = new ArrayList<>(listThreads());
            idx.removeIf(s -> s.id.equals(data.summary.id));
            idx.add(0, new ThreadSummary(data.summary.id, title, now, data.summary.activeNodeName, msgCount));
            while (idx.size() > MAX_THREADS) {
                ThreadSummary dropped = idx.remove(idx.size() - 1);
                File df = new File(dir, dropped.id + ".json");
                if (df.isFile()) df.delete();
            }
            saveIndex(idx);
        } catch (Exception ignored) { }
    }

    synchronized void deleteThread(String id) {
        if (!isSafeId(id)) return;
        File tf = new File(dir, id + ".json");
        if (tf.isFile()) tf.delete();
        List<ThreadSummary> idx = new ArrayList<>(listThreads());
        idx.removeIf(s -> s.id.equals(id));
        saveIndex(idx);
    }

    private void saveIndex(List<ThreadSummary> idx) {
        try {
            if (!dir.exists()) dir.mkdirs();
            List<Object> arr = new ArrayList<>();
            for (ThreadSummary s : idx) {
                arr.add(MiniJson.obj("id", s.id, "title", s.title, "updatedAtMs", s.updatedAtMs,
                        "activeNodeName", s.activeNodeName, "messageCount", s.messageCount));
            }
            Files.write(indexFile.toPath(), MiniJson.stringify(arr).getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        } catch (Exception ignored) { }
    }

    private static boolean isSafeId(String id) {
        return id != null && id.matches("^[A-Za-z0-9_-]{1,64}$");
    }
}

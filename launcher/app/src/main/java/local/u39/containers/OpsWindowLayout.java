package local.u39.containers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * v10.2.0 Pure-Java geometry, clamping, slash quick-commands, and turn metrics helper for 「小 A」 PiP window.
 * Zero Android dependencies so every formula is verified on the host JVM.
 */
final class OpsWindowLayout {

    static final class RectState {
        final int x;
        final int y;
        final int width;
        final int height;

        RectState(int x, int y, int width, int height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }
    }

    static final class SlashCommand {
        final String command;
        final String title;
        final String desc;
        final String prompt;
        final String skillAddon;
        final boolean isNewThread;

        SlashCommand(String command, String title, String desc, String prompt, String skillAddon, boolean isNewThread) {
            this.command = command;
            this.title = title;
            this.desc = desc;
            this.prompt = prompt;
            this.skillAddon = skillAddon;
            this.isNewThread = isNewThread;
        }
    }

    private static final List<SlashCommand> SLASH_COMMANDS;

    static {
        List<SlashCommand> list = new ArrayList<>();
        list.add(new SlashCommand(
                "/巡检",
                "全集群巡检",
                "实时探活并汇总异常节点、负载与内存水位",
                "执行一次全集群实时探活与深度巡检，按表格汇总各节点状态、CPU/内存/磁盘与异常服务。",
                "优先调用 probe_cluster 实时探活，再基于真实返回数据输出简洁表格与待处理建议。",
                false));
        list.add(new SlashCommand(
                "/异常",
                "排查异常服务",
                "定位 failed systemd 单元并给出修复命令",
                "检查当前目标及全集群所有异常的 systemd 单元，分析失败原因并给出排查建议。",
                "聚焦异常 systemd 单元、日志摘录与根因分析；执行重启或 reset-failed 前先说明影响面。",
                false));
        list.add(new SlashCommand(
                "/容器",
                "容器健康检查",
                "检查 Docker/Podman 运行态与退出容器",
                "检查当前目标节点上的容器运行状态、异常退出容器及资源占用概况。",
                "使用只读工具检查容器列表与日志摘要，明确指出异常容器及可能原因。",
                false));
        list.add(new SlashCommand(
                "/磁盘",
                "磁盘空间分析",
                "排查分区占用与可清理大目录/镜像缓存",
                "分析当前目标节点的磁盘与 inode 使用率，找出占空间最大的目录或 Docker 缓存并给出清理建议。",
                "只做只读检查，清理操作必须先说明预计释放空间与风险。",
                false));
        list.add(new SlashCommand(
                "/网络",
                "网络与端口诊断",
                "检查监听端口、转发隧道与连通性",
                "检查当前目标节点的监听端口、TCP 连接态与端口转发/SSH 隧道状态。",
                "区分平板本机 UML 与远端 SSH 节点，只输出核实过的端口与连接状态。",
                false));
        list.add(new SlashCommand(
                "/新对话",
                "开启新对话",
                "清空当前窗口并新建持久化会话",
                "",
                "",
                true));
        SLASH_COMMANDS = Collections.unmodifiableList(list);
    }

    private OpsWindowLayout() { }

    static RectState clampWindow(int x,
                                 int y,
                                 int width,
                                 int height,
                                 int screenW,
                                 int screenH,
                                 int minW,
                                 int minH,
                                 int maxW,
                                 int maxH,
                                 int margin) {
        int safeMargin = Math.max(0, margin);
        int availW = Math.max(1, screenW - safeMargin * 2);
        int availH = Math.max(1, screenH - safeMargin * 2);

        int effMaxW = Math.max(1, Math.min(maxW, availW));
        int effMaxH = Math.max(1, Math.min(maxH, availH));
        int effMinW = Math.max(1, Math.min(minW, effMaxW));
        int effMinH = Math.max(1, Math.min(minH, effMaxH));

        int w = clamp(width, effMinW, effMaxW);
        int h = clamp(height, effMinH, effMaxH);

        int maxX = Math.max(safeMargin, screenW - w - safeMargin);
        int maxY = Math.max(safeMargin, screenH - h - safeMargin);
        int cx = clamp(x, safeMargin, maxX);
        int cy = clamp(y, safeMargin, maxY);
        return new RectState(cx, cy, w, h);
    }

    static int[] clampBubble(int x, int y, int bubbleW, int bubbleH, int screenW, int screenH, int margin) {
        int safeMargin = Math.max(0, margin);
        int bw = Math.max(0, bubbleW);
        int bh = Math.max(0, bubbleH);
        int maxX = Math.max(safeMargin, screenW - bw - safeMargin);
        int maxY = Math.max(safeMargin, screenH - bh - safeMargin);
        return new int[]{clamp(x, safeMargin, maxX), clamp(y, safeMargin, maxY)};
    }

    static List<SlashCommand> slashCommands() {
        return SLASH_COMMANDS;
    }

    static SlashCommand matchSlash(String input) {
        if (input == null) return null;
        String trimmed = input.trim();
        if (!trimmed.startsWith("/")) return null;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (SlashCommand sc : SLASH_COMMANDS) {
            if (sc.command.toLowerCase(Locale.ROOT).equals(lower)) {
                return sc;
            }
        }
        return null;
    }

    static final int DEFAULT_CONTEXT_BUDGET = 24000;

    static final class ModelDisplay {
        final String providerTag;
        final String shortName;
        final String fullId;

        ModelDisplay(String providerTag, String shortName, String fullId) {
            this.providerTag = providerTag == null ? "" : providerTag;
            this.shortName = shortName == null ? "" : shortName;
            this.fullId = fullId == null ? "" : fullId;
        }
    }

    static final class ContextUsage {
        final int usedTokens;
        final int budgetTokens;
        final int percent;
        final int level; // 0 = OK (<70%), 1 = WARN (70..87%), 2 = HIGH (>=88%)

        ContextUsage(int usedTokens, int budgetTokens, int percent, int level) {
            this.usedTokens = Math.max(0, usedTokens);
            this.budgetTokens = Math.max(1, budgetTokens);
            this.percent = clamp(percent, 0, 100);
            this.level = clamp(level, 0, 2);
        }
    }

    static int[] snapBubbleToEdge(int x, int y, int bubbleW, int bubbleH, int screenW, int screenH, int margin) {
        int safeMargin = Math.max(0, margin);
        int bw = Math.max(0, bubbleW);
        int[] c = clampBubble(x, y, bw, bubbleH, screenW, screenH, safeMargin);
        int center = c[0] + bw / 2;
        int snappedX = center < screenW / 2
                ? safeMargin
                : Math.max(safeMargin, screenW - bw - safeMargin);
        return new int[]{snappedX, c[1]};
    }

    static RectState adjustWindowForIme(RectState saved,
                                        int screenW,
                                        int screenH,
                                        int imeBottomPx,
                                        int minW,
                                        int minH,
                                        int maxW,
                                        int maxH,
                                        int margin) {
        if (saved == null) {
            return clampWindow(margin, margin, minW, minH, screenW, screenH, minW, minH, maxW, maxH, margin);
        }
        int safeMargin = Math.max(0, margin);
        int usableH = Math.max(1, screenH - Math.max(0, imeBottomPx));
        int availH = Math.max(1, usableH - safeMargin * 2);
        int effMinH = Math.min(minH, availH);
        int effMaxH = Math.min(maxH, availH);
        return clampWindow(saved.x, saved.y, saved.width, saved.height,
                screenW, usableH, minW, effMinH, maxW, effMaxH, safeMargin);
    }

    static ModelDisplay parseModelDisplay(String modelId) {
        if (modelId == null) return new ModelDisplay("", "", "");
        String trimmed = modelId.trim();
        if (trimmed.isEmpty()) return new ModelDisplay("", "", "");
        int slash = trimmed.indexOf('/');
        if (slash > 0 && slash < trimmed.length() - 1) {
            return new ModelDisplay(
                    trimmed.substring(0, slash).trim(),
                    trimmed.substring(slash + 1).trim(),
                    trimmed);
        }
        return new ModelDisplay("", trimmed, trimmed);
    }

    static List<String> extractModelGroups(List<String> enabled, List<String> fetched) {
        Set<String> tags = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        boolean hasUnprefixed = false;
        if (enabled != null) {
            for (String m : enabled) {
                ModelDisplay md = parseModelDisplay(m);
                if (md.fullId.isEmpty()) continue;
                if (!md.providerTag.isEmpty()) tags.add(md.providerTag);
                else hasUnprefixed = true;
            }
        }
        if (fetched != null) {
            for (String m : fetched) {
                ModelDisplay md = parseModelDisplay(m);
                if (md.fullId.isEmpty()) continue;
                if (!md.providerTag.isEmpty()) tags.add(md.providerTag);
                else hasUnprefixed = true;
            }
        }
        List<String> out = new ArrayList<>();
        out.add("全部");
        out.addAll(tags);
        if (hasUnprefixed && !tags.isEmpty()) {
            out.add("其他");
        }
        return out;
    }

    static boolean matchesModelGroup(String modelId, String group) {
        if (group == null || group.isEmpty() || "全部".equals(group)) return true;
        ModelDisplay md = parseModelDisplay(modelId);
        if ("其他".equals(group)) return md.providerTag.isEmpty();
        return md.providerTag.equalsIgnoreCase(group);
    }

    static String formatStreamSpeed(int chars, long elapsedMs) {
        if (chars <= 0 || elapsedMs < 250L) return "";
        long rate = Math.round(chars * 1000.0 / elapsedMs);
        if (rate <= 0L) return "";
        return rate + " 字/s";
    }

    static String formatTurnMeta(int steps, long elapsedMs, int approxChars) {
        int safeSteps = Math.max(1, steps);
        long safeMs = Math.max(0L, elapsedMs);
        double sec = safeMs / 1000.0;
        String timeStr = sec >= 10.0
                ? String.format(Locale.US, "%.0fs", sec)
                : String.format(Locale.US, "%.1fs", sec);
        int safeChars = Math.max(0, approxChars);
        if (safeChars <= 0) {
            return safeSteps + " 步 · " + timeStr;
        }
        return safeSteps + " 步 · " + timeStr + " · ~" + safeChars + " 字";
    }

    static String formatTurnMetaWithSpeed(int steps, long elapsedMs, int approxChars) {
        String base = formatTurnMeta(steps, elapsedMs, approxChars);
        String spd = formatStreamSpeed(approxChars, elapsedMs);
        return spd.isEmpty() ? base : (base + " · " + spd);
    }

    static ContextUsage estimateContextUsage(List<OpsLlmClient.LlmMessage> history, int budgetTokens) {
        int budget = Math.max(1, budgetTokens);
        int used = 0;
        if (history != null) {
            for (OpsLlmClient.LlmMessage m : history) {
                if (m == null) continue;
                used += 12;
                used += estimateTextTokens(m.content);
                if (m.toolCalls != null) {
                    for (OpsLlmClient.ToolCall tc : m.toolCalls) {
                        if (tc == null) continue;
                        used += estimateTextTokens(tc.name) + estimateTextTokens(tc.argumentsJson);
                    }
                }
            }
        }
        int percent = Math.min(100, Math.round(used * 100f / budget));
        int level = percent >= 88 ? 2 : (percent >= 70 ? 1 : 0);
        return new ContextUsage(used, budget, percent, level);
    }

    private static int estimateTextTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        int cjk = 0;
        int ascii = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch > 127) cjk++;
            else ascii++;
        }
        return cjk + (ascii / 4);
    }

    static String formatTokenCount(int tokens) {
        int safe = Math.max(0, tokens);
        if (safe < 1000) return String.valueOf(safe);
        return String.format(Locale.US, "%.1fk", safe / 1000.0);
    }

    static List<String> extractThreadNodes(List<OpsThreadStore.ThreadSummary> all, String activeNodeName) {
        Set<String> seen = new LinkedHashSet<>();
        seen.add("全部");
        if (activeNodeName != null && !activeNodeName.trim().isEmpty()) {
            seen.add(activeNodeName.trim());
        }
        if (all != null) {
            for (OpsThreadStore.ThreadSummary s : all) {
                if (s != null && s.activeNodeName != null && !s.activeNodeName.trim().isEmpty()) {
                    seen.add(s.activeNodeName.trim());
                }
            }
        }
        return new ArrayList<>(seen);
    }

    static List<OpsThreadStore.ThreadSummary> filterThreadsByNode(List<OpsThreadStore.ThreadSummary> all, String nodeFilter) {
        if (all == null || all.isEmpty()) return Collections.emptyList();
        if (nodeFilter == null || nodeFilter.trim().isEmpty() || "全部".equals(nodeFilter.trim())) {
            return new ArrayList<>(all);
        }
        String target = nodeFilter.trim();
        List<OpsThreadStore.ThreadSummary> out = new ArrayList<>();
        for (OpsThreadStore.ThreadSummary s : all) {
            if (s != null && target.equals(s.activeNodeName == null ? "" : s.activeNodeName.trim())) {
                out.add(s);
            }
        }
        return out;
    }

    private static int clamp(int val, int min, int max) {
        if (max < min) return min;
        return Math.max(min, Math.min(max, val));
    }
}

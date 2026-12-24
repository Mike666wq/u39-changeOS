package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.BatteryManager;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ExecutorService;

/**
 * 2.1 Developer Toolchains, AI Agent Workspace, USB Peripheral Read-Only Probe & Thermal/Power Bench UI.
 * Hosted as sub-tab #3 ("开发与性能") inside InstanceHubUi.
 */
final class DevWorkspaceUi {
    interface Callbacks {
        void onImportAgentTemplate(String name, String yaml);
        default void onImportAgentTemplateWithEnv(String name, String yaml, String envContent) {
            onImportAgentTemplate(name, yaml);
        }
        void onOpenUmlTerminal();
    }

    private final Activity act;
    private final ThemePalette p;
    private final GuestFiles files;
    private final ExecutorService bg;
    private final Handler ui;
    private final Callbacks cb;
    private final ThermalPowerBench bench;

    private TextView liveMetricsTv;
    private TextView deltaSummaryTv;
    private LinearLayout benchHistoryBox;
    private TextView toolchainStatusTv;
    private EditText workspaceNameEt;
    private TextView workspaceOutputTv;
    private TextView usbStatusTv;

    DevWorkspaceUi(Activity act, ThemePalette p, GuestFiles files, ExecutorService bg, Handler ui, Callbacks cb) {
        this.act = act;
        this.p = p;
        this.files = files;
        this.bg = bg;
        this.ui = ui;
        this.cb = cb;
        this.bench = new ThermalPowerBench(files.home);
    }

    View buildPage() {
        ScrollView scroll = new ScrollView(act);
        LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(act, 20), UiKit.dp(act, 14), UiKit.dp(act, 20), UiKit.dp(act, 24));

        // 1. Thermal, Power & Performance Baseline Card
        LinearLayout benchCard = UiKit.panel(act, p);
        LinearLayout bHead = new LinearLayout(act);
        bHead.setOrientation(LinearLayout.HORIZONTAL);
        bHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout bCol = new LinearLayout(act);
        bCol.setOrientation(LinearLayout.VERTICAL);
        bCol.addView(UiKit.text(act, "温度、功耗与性能基线对比（2.1 · 只读）", 16, p.FG, true));
        bCol.addView(UiKit.text(act, "对比停机基线与 UML 运行态的电池温度、估算功率及启动耗时，不修改任何系统设置", 12, p.MUTED, false), UiKit.gapTop(act, 2));
        bHead.addView(bCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button sampleBtn = UiKit.button(act, p, "采集快照", UiKit.BtnStyle.PRIMARY, true);
        sampleBtn.setOnClickListener(v -> captureBenchmarkSample());
        bHead.addView(sampleBtn, UiKit.gapEnd(act, 8));
        Button clearBtn = UiKit.button(act, p, "清空", UiKit.BtnStyle.SECONDARY, true);
        clearBtn.setOnClickListener(v -> {
            bench.clear();
            refresh();
            Toast.makeText(act, "已清空性能基线记录", Toast.LENGTH_SHORT).show();
        });
        bHead.addView(clearBtn);
        benchCard.addView(bHead);

        liveMetricsTv = UiKit.text(act, "正在读取实时电池与温区信息…", 12, p.FG, false);
        benchCard.addView(liveMetricsTv, UiKit.gapTop(act, 8));

        deltaSummaryTv = UiKit.text(act, "", 12, p.ACCENT, true);
        benchCard.addView(deltaSummaryTv, UiKit.gapTop(act, 6));

        benchHistoryBox = new LinearLayout(act);
        benchHistoryBox.setOrientation(LinearLayout.VERTICAL);
        benchCard.addView(benchHistoryBox, UiKit.gapTop(act, 8));
        body.addView(benchCard);

        // 2. Developer Toolchains Card
        LinearLayout tcCard = UiKit.panel(act, p);
        LinearLayout tcHead = new LinearLayout(act);
        tcHead.setOrientation(LinearLayout.HORIZONTAL);
        tcHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout tcCol = new LinearLayout(act);
        tcCol.setOrientation(LinearLayout.VERTICAL);
        tcCol.addView(UiKit.text(act, "开发工具链与持久化环境（/persist/dev）", 16, p.FG, true));
        tcCol.addView(UiKit.text(act, "Python / Git / Node.js / C-C++ 版本探测、安装命令与重启不丢的 /persist/dev/profile.sh 初始化", 12, p.MUTED, false), UiKit.gapTop(act, 2));
        tcHead.addView(tcCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button initDevBtn = UiKit.button(act, p, "初始化 /persist/dev", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        initDevBtn.setOnClickListener(v -> initPersistentDevEnv());
        tcHead.addView(initDevBtn, UiKit.gapEnd(act, 6));
        Button probeBtn = UiKit.button(act, p, "探测已安装版本", UiKit.BtnStyle.SECONDARY, true);
        probeBtn.setOnClickListener(v -> probeToolchains());
        tcHead.addView(probeBtn);
        tcCard.addView(tcHead);

        toolchainStatusTv = UiKit.text(act, "点击「探测已安装版本」检查当前 UML 客体已安装工具链。", 12, p.MUTED, false);
        tcCard.addView(toolchainStatusTv, UiKit.gapTop(act, 8));

        for (DevWorkspaceCatalog.Toolchain tc : DevWorkspaceCatalog.toolchains()) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, UiKit.dp(act, 6), 0, UiKit.dp(act, 6));

            LinearLayout info = new LinearLayout(act);
            info.setOrientation(LinearLayout.VERTICAL);
            info.addView(UiKit.text(act, tc.name + "（约 " + tc.approxDiskMb + " MiB）", 13, p.FG, true));
            info.addView(UiKit.text(act, tc.summary + " · " + tc.installCmd, 11, p.MUTED, false), UiKit.gapTop(act, 2));
            row.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button copyBtn = UiKit.button(act, p, "复制命令", UiKit.BtnStyle.SECONDARY, true);
            copyBtn.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("u39_cmd", tc.installCmd));
                Toast.makeText(act, "已复制安装命令，可前往终端粘贴执行", Toast.LENGTH_SHORT).show();
            });
            row.addView(copyBtn, UiKit.gapEnd(act, 6));

            Button termBtn = UiKit.button(act, p, "去终端", UiKit.BtnStyle.SECONDARY, true);
            termBtn.setOnClickListener(v -> {
                if (cb != null) cb.onOpenUmlTerminal();
            });
            row.addView(termBtn);
            tcCard.addView(row);
        }
        body.addView(tcCard, UiKit.gapTop(act, 12));

        // 3. AI Agent Isolated Workspace Card
        LinearLayout agCard = UiKit.panel(act, p);
        agCard.addView(UiKit.text(act, "AI Agent 隔离工作区（/persist/workspaces/）", 16, p.FG, true));
        agCard.addView(UiKit.text(act, "创建非特权、不挂载 docker.sock 的隔离 Agent 目录与 ARM64 Python 编排模板", 12, p.MUTED, false), UiKit.gapTop(act, 2));

        LinearLayout agRow = new LinearLayout(act);
        agRow.setOrientation(LinearLayout.HORIZONTAL);
        agRow.setGravity(Gravity.CENTER_VERTICAL);
        workspaceNameEt = UiKit.input(act, p, "工作区名（如 my-agent）", false);
        workspaceNameEt.setText("my-agent");
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        etLp.rightMargin = UiKit.dp(act, 8);
        agRow.addView(workspaceNameEt, etLp);

        Button initWsBtn = UiKit.button(act, p, "初始化目录", UiKit.BtnStyle.SECONDARY, true);
        initWsBtn.setOnClickListener(v -> initAgentWorkspace());
        agRow.addView(initWsBtn, UiKit.gapEnd(act, 8));

        Button tplWsBtn = UiKit.button(act, p, "载入 Agent 模板", UiKit.BtnStyle.PRIMARY, true);
        tplWsBtn.setOnClickListener(v -> importAgentComposeTemplate());
        agRow.addView(tplWsBtn);
        agCard.addView(agRow, UiKit.gapTop(act, 8));

        workspaceOutputTv = UiKit.text(act, "工作区将严格隔离在 /persist/workspaces/<名称> 下，防止路径穿越。", 12, p.MUTED, false);
        agCard.addView(workspaceOutputTv, UiKit.gapTop(act, 6));
        body.addView(agCard, UiKit.gapTop(act, 12));

        // 4. USB / OTG Peripheral Read-Only Probe Card
        LinearLayout usbCard = UiKit.panel(act, p);
        LinearLayout uHead = new LinearLayout(act);
        uHead.setOrientation(LinearLayout.HORIZONTAL);
        uHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout uCol = new LinearLayout(act);
        uCol.setOrientation(LinearLayout.VERTICAL);
        uCol.addView(UiKit.text(act, "外设与 USB 只读探测（Android UsbManager）", 16, p.FG, true));
        uCol.addView(UiKit.text(act, "只读枚举当前已接入平板的 USB/OTG 设备；UML 客体运行于非 Root 沙箱，不直接直通宿主 USB 节点", 12, p.MUTED, false), UiKit.gapTop(act, 2));
        uHead.addView(uCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button scanUsbBtn = UiKit.button(act, p, "扫描 USB", UiKit.BtnStyle.SECONDARY, true);
        scanUsbBtn.setOnClickListener(v -> refreshUsbDevices());
        uHead.addView(scanUsbBtn);
        usbCard.addView(uHead);

        usbStatusTv = UiKit.text(act, "正在扫描已连接 USB 外设…", 12, p.MUTED, false);
        usbCard.addView(usbStatusTv, UiKit.gapTop(act, 8));
        body.addView(usbCard, UiKit.gapTop(act, 12));

        scroll.addView(body);
        refresh();
        return scroll;
    }

    void refresh() {
        updateLiveMetrics();
        renderBenchHistory();
        refreshUsbDevices();
    }

    private ThermalPowerBench.Sample readCurrentSample() {
        Intent bi = act.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int pct = -1;
        double tempC = 0.0;
        int mv = 0;
        if (bi != null) {
            int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            if (level >= 0 && scale > 0) pct = (level * 100) / scale;
            tempC = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0;
            mv = bi.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
        }
        int currentUa = 0;
        try {
            BatteryManager bm = (BatteryManager) act.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int val = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                if (val != Integer.MIN_VALUE) currentUa = val;
            }
        } catch (Exception ignored) {
        }
        boolean running = GuestService.canSend();
        double thC = ThermalPowerBench.readMaxThermalZoneC();
        long bootMs = GuestService.lastBootDurationMs;
        String label = running ? "UML 运行态" : "停机基线";
        return new ThermalPowerBench.Sample(
                System.currentTimeMillis(), label, running, pct, tempC, mv, currentUa, thC, bootMs, 0, 0);
    }

    private void updateLiveMetrics() {
        if (liveMetricsTv == null) return;
        ThermalPowerBench.Sample s = readCurrentSample();
        String pow = s.powerWatts >= 0 ? String.format(Locale.US, "%.2f W (%.0f mA @ %d mV)",
                s.powerWatts, Math.abs(s.currentUa) / 1000.0, s.voltageMv) : "电流传感器未提供";
        String th = s.thermalMaxC > 0 ? String.format(Locale.US, "%.1f°C", s.thermalMaxC) : "SELinux 只读受限";
        String boot = s.bootMs > 0 ? String.format(Locale.US, "%.1fs", s.bootMs / 1000.0) : "未记录";
        liveMetricsTv.setText(String.format(Locale.US,
                "当前状态：%s · 电量 %d%% · 电池温度 %.1f°C · 估算功率 %s · 宿主温区 %s · 最近启动 %s",
                s.label, s.batteryPct, s.batteryTempC, pow, th, boot));
    }

    private void captureBenchmarkSample() {
        bg.execute(() -> {
            ThermalPowerBench.Sample base = readCurrentSample();
            long memUsed = 0, memTotal = 0;
            if (base.linuxRunning) {
                try {
                    PtyClient.ExecResult er = PtyClient.exec(GuestService.sessionToken, "free -m | awk 'NR==2{print $3\" \"$2}'", 4000, null);
                    String out = er == null || er.output == null ? "" : er.output;
                    String[] parts = out.trim().split("\\s+");
                    if (parts.length >= 2) {
                        memUsed = Long.parseLong(parts[0]);
                        memTotal = Long.parseLong(parts[1]);
                    }
                } catch (Exception ignored) {
                }
            }
            ThermalPowerBench.Sample full = new ThermalPowerBench.Sample(
                    base.timestampMs, base.label, base.linuxRunning, base.batteryPct,
                    base.batteryTempC, base.voltageMv, base.currentUa, base.thermalMaxC,
                    base.bootMs, memUsed, memTotal);
            try {
                bench.append(full);
                ui.post(() -> {
                    updateLiveMetrics();
                    renderBenchHistory();
                    Toast.makeText(act, "已记录「" + full.label + "」性能快照", Toast.LENGTH_SHORT).show();
                });
            } catch (IOException e) {
                ui.post(() -> Toast.makeText(act, "记录失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void renderBenchHistory() {
        if (benchHistoryBox == null || deltaSummaryTv == null) return;
        List<ThermalPowerBench.Sample> samples = bench.load();
        deltaSummaryTv.setText(ThermalPowerBench.formatDeltaSummary(samples));
        benchHistoryBox.removeAllViews();
        int start = Math.max(0, samples.size() - 6);
        for (int i = samples.size() - 1; i >= start; i--) {
            TextView tv = UiKit.text(act, ThermalPowerBench.formatSampleLine(samples.get(i)), 11, p.MUTED, false);
            benchHistoryBox.addView(tv, UiKit.gapTop(act, 3));
        }
    }

    private void probeToolchains() {
        if (!GuestService.canSend()) {
            toolchainStatusTv.setText("Linux 当前未运行：请先点击左下角「启动 Linux」，再执行客体工具链探测。");
            return;
        }
        toolchainStatusTv.setText("正在只读探测 UML 客体已安装开发工具链…");
        bg.execute(() -> {
            try {
                PtyClient.ExecResult er = PtyClient.exec(GuestService.sessionToken, DevWorkspaceCatalog.buildCombinedProbeCommand(), 8000, null);
                String out = er == null || er.output == null ? "" : er.output;
                Map<String, String> res = DevWorkspaceCatalog.parseProbeOutput(out);
                StringBuilder sb = new StringBuilder("探测结果：");
                for (DevWorkspaceCatalog.Toolchain tc : DevWorkspaceCatalog.toolchains()) {
                    String v = res.getOrDefault(tc.id, "MISSING");
                    sb.append("\n• ").append(tc.name).append("：")
                            .append("MISSING".equals(v) ? "未安装" : v);
                }
                final String msg = sb.toString();
                ui.post(() -> toolchainStatusTv.setText(msg));
            } catch (Exception e) {
                ui.post(() -> toolchainStatusTv.setText("探测失败：" + e.getMessage()));
            }
        });
    }

    private void initAgentWorkspace() {
        String raw = workspaceNameEt == null ? "" : workspaceNameEt.getText().toString();
        String safe = DevWorkspaceCatalog.sanitizeWorkspaceName(raw);
        if (safe == null) {
            workspaceOutputTv.setText("名称不合法：仅支持小写字母、数字、- 和 _（1–32 字符，禁止路径穿越）。");
            return;
        }
        if (!GuestService.canSend()) {
            workspaceOutputTv.setText("Linux 当前未运行：启动后将在 " + DevWorkspaceCatalog.workspacePath(safe) + " 初始化工作区。");
            return;
        }
        workspaceOutputTv.setText("正在初始化工作区 " + DevWorkspaceCatalog.workspacePath(safe) + " …");
        bg.execute(() -> {
            try {
                PtyClient.ExecResult er = PtyClient.exec(GuestService.sessionToken, DevWorkspaceCatalog.buildInitWorkspaceCommand(safe), 8000, null);
                String out = er == null || er.output == null ? "" : er.output;
                ui.post(() -> workspaceOutputTv.setText("已初始化 " + DevWorkspaceCatalog.workspacePath(safe)
                        + "（已生成 README.md / .env.example / agent_check.py）：\n" + out.trim()));
            } catch (Exception e) {
                ui.post(() -> workspaceOutputTv.setText("初始化失败：" + e.getMessage()));
            }
        });
    }

    private void initPersistentDevEnv() {
        if (!GuestService.canSend()) {
            toolchainStatusTv.setText("Linux 当前未运行：启动后可一键初始化 /persist/dev（pip/npm/go 缓存与 profile.sh）。");
            return;
        }
        toolchainStatusTv.setText("正在初始化持久化开发环境 /persist/dev …");
        bg.execute(() -> {
            PtyClient.ExecResult er = PtyClient.exec(GuestService.sessionToken, DevWorkspaceCatalog.buildInitPersistentDevEnvCommand(), 8000, null);
            String out = er == null || er.output == null ? "" : er.output.trim();
            ui.post(() -> toolchainStatusTv.setText("已初始化 /persist/dev（终端可执行 source /persist/dev/profile.sh 加载持久化缓存与 venv）：\n" + out));
        });
    }

    private void importAgentComposeTemplate() {
        String raw = workspaceNameEt == null ? "" : workspaceNameEt.getText().toString();
        String safe = DevWorkspaceCatalog.sanitizeWorkspaceName(raw);
        if (safe == null) {
            Toast.makeText(act, "请输入合法工作区名（如 my-agent）", Toast.LENGTH_SHORT).show();
            return;
        }
        List<DevWorkspaceCatalog.AgentPreset> presets = DevWorkspaceCatalog.agentPresets();
        String[] labels = new String[presets.size() + 3];
        for (int i = 0; i < presets.size(); i++) {
            DevWorkspaceCatalog.AgentPreset ap = presets.get(i);
            labels[i] = ap.name + "（" + ap.memLimit + "/" + ap.cpuLimit + "核 · " + ap.apiKeyEnvName + "）";
        }
        labels[presets.size()] = "基础 Python 3.12 隔离工作区（无密钥 · 256m）";
        labels[presets.size() + 1] = "基础 Node.js 22 隔离工作区（无密钥 · 256m）";
        labels[presets.size() + 2] = "基础 Shell+Git 隔离工作区（无密钥 · 128m）";

        new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("选择 AI Agent 沙箱模板（" + safe + "）")
                .setItems(labels, (d, idx) -> {
                    if (idx < presets.size()) {
                        promptAgentEnvAndImport(safe, presets.get(idx));
                    } else {
                        String[] runtimes = { "python", "node", "shell" };
                        String rt = runtimes[idx - presets.size()];
                        if (cb != null) {
                            cb.onImportAgentTemplate("AI Agent (" + safe + " · " + rt + ")",
                                    DevWorkspaceCatalog.agentWorkspaceComposeYaml(safe, rt));
                        }
                    }
                })
                .setNegativeButton("取消", null).show();
    }

    private void promptAgentEnvAndImport(String safeName, DevWorkspaceCatalog.AgentPreset preset) {
        ScrollView sv = new ScrollView(act);
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(act, 16), UiKit.dp(act, 10), UiKit.dp(act, 16), UiKit.dp(act, 6));
        box.addView(UiKit.text(act, preset.summary + "\n密钥仅保存至实例隔离 .env（chmod 600，绝不写入 Compose YAML）。", 12, p.MUTED, false));
        box.addView(UiKit.text(act, DevWorkspaceCatalog.agentEnvGuide(preset.id), 11, p.INFO, false), UiKit.gapTop(act, 6));

        box.addView(UiKit.text(act, "1. API Base URL（可选，用官方接口直接留空；用中转站填 https://.../v1）", 12, p.FG, true), UiKit.gapTop(act, 8));
        EditText baseEt = UiKit.input(act, p, "留空使用官方地址，或填写兼容中转地址", false);
        box.addView(baseEt, UiKit.gapTop(act, 3));

        box.addView(UiKit.text(act, "2. 默认模型名（MODEL_NAME，可随时修改）", 12, p.FG, true), UiKit.gapTop(act, 8));
        EditText modelEt = UiKit.input(act, p, "模型名（默认：" + preset.defaultModel + "）", false);
        modelEt.setText(preset.defaultModel);
        box.addView(modelEt, UiKit.gapTop(act, 3));

        box.addView(UiKit.text(act, "3. 密钥（" + preset.apiKeyEnvName + "，可先留空稍后在编排 .env 补填）", 12, p.FG, true), UiKit.gapTop(act, 8));
        EditText keyEt = UiKit.input(act, p, "填写 " + preset.apiKeyEnvName + "（留空也可先创建容器）", false);
        keyEt.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(keyEt, UiKit.gapTop(act, 3));

        LinearLayout keyTools = new LinearLayout(act);
        keyTools.setOrientation(LinearLayout.HORIZONTAL);
        final boolean[] keyVisible = { false };
        Button toggleKeyBtn = UiKit.button(act, p, "显示密钥", UiKit.BtnStyle.GHOST, true);
        toggleKeyBtn.setOnClickListener(v -> {
            keyVisible[0] = !keyVisible[0];
            keyEt.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                    | (keyVisible[0] ? android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                            : android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD));
            keyEt.setSelection(keyEt.getText().length());
            toggleKeyBtn.setText(keyVisible[0] ? "隐藏密钥" : "显示密钥");
        });
        keyTools.addView(toggleKeyBtn, UiKit.gapEnd(act, 6));

        Button pasteKeyBtn = UiKit.button(act, p, "粘贴剪贴板", UiKit.BtnStyle.GHOST, true);
        pasteKeyBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(act);
                if (cs != null && cs.length() > 0) {
                    keyEt.setText(cs.toString().trim());
                    keyEt.setSelection(keyEt.getText().length());
                    Toast.makeText(act, "已粘贴至 " + preset.apiKeyEnvName, Toast.LENGTH_SHORT).show();
                    return;
                }
            }
            Toast.makeText(act, "剪贴板为空", Toast.LENGTH_SHORT).show();
        });
        keyTools.addView(pasteKeyBtn);
        box.addView(keyTools, UiKit.gapTop(act, 4));
        sv.addView(box);

        new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("配置沙箱 .env · " + preset.name)
                .setView(sv)
                .setPositiveButton("生成模板并保存 .env", (d, w) -> {
                    String envContent = DevWorkspaceCatalog.buildAgentEnvTemplate(
                            preset.id, baseEt.getText().toString(), keyEt.getText().toString(), modelEt.getText().toString());
                    if (cb != null) {
                        cb.onImportAgentTemplateWithEnv("Agent: " + safeName + " (" + preset.id + ")",
                                DevWorkspaceCatalog.agentPresetComposeYaml(safeName, preset.id),
                                envContent);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void refreshUsbDevices() {
        if (usbStatusTv == null) return;
        try {
            UsbManager um = (UsbManager) act.getSystemService(Context.USB_SERVICE);
            if (um == null) {
                usbStatusTv.setText("当前设备未提供 Android UsbManager 服务。");
                return;
            }
            HashMap<String, UsbDevice> map = um.getDeviceList();
            if (map == null || map.isEmpty()) {
                usbStatusTv.setText("当前未检测到已接入的外部 USB / OTG 设备（仅只读查询 Android UsbManager）。");
                return;
            }
            StringBuilder sb = new StringBuilder("检测到 " + map.size() + " 个 USB 设备：");
            for (UsbDevice d : map.values()) {
                sb.append(String.format(Locale.US, "\n• %s (VID:0x%04X PID:0x%04X · Class:%d · %s)",
                        d.getProductName() != null ? d.getProductName() : d.getDeviceName(),
                        d.getVendorId(), d.getProductId(), d.getDeviceClass(), d.getDeviceName()));
            }
            usbStatusTv.setText(sb.toString());
        } catch (Exception e) {
            usbStatusTv.setText("USB 探测受限：" + e.getMessage());
        }
    }
}

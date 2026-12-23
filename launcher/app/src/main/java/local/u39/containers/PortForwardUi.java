package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ExecutorService;

/**
 * 1.3 Modular UI Controller for Dynamic Port Forwarding & HTTP Health Probing.
 */
final class PortForwardUi {
    private final Activity act;
    private final ThemePalette p;
    private final PortForwardStore store;
    private final ExecutorService bg;
    private final Handler ui;
    private final Runnable onToastChanged;
    private LinearLayout listBox;
    private Button probeAllBtn;
    private final Map<Integer, PortForwardStore.ProbeResult> probes = new HashMap<>();

    PortForwardUi(Activity act, ThemePalette p, PortForwardStore store,
                  ExecutorService bg, Handler ui, Runnable onToastChanged) {
        this.act = act;
        this.p = p;
        this.store = store;
        this.bg = bg;
        this.ui = ui;
        this.onToastChanged = onToastChanged;
    }

    View buildPanel() {
        LinearLayout panel = UiKit.panel(act, p);
        LinearLayout titleRow = new LinearLayout(act);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = new LinearLayout(act);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(UiKit.text(act, "本机端口转发与服务健康（动态端口表）", 15, p.FG, true));
        titleCol.addView(UiKit.text(act, "Android 端口 ↔ 客体 UML 端口 ↔ 容器发布端口（默认仅绑定 127.0.0.1；新增或删改需重启 Linux 生效）", 11, p.MUTED, false), UiKit.gapTop(act, 2));
        titleRow.addView(titleCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button probeAllBtn = UiKit.button(act, p, "全部检测", UiKit.BtnStyle.SECONDARY, true);
        probeAllBtn.setOnClickListener(v -> probeAll());
        this.probeAllBtn = probeAllBtn;
        titleRow.addView(probeAllBtn, UiKit.gapEnd(act, 6));

        Button addBtn = UiKit.button(act, p, "+ 添加端口映射", UiKit.BtnStyle.PRIMARY, true);
        addBtn.setOnClickListener(v -> showAddDialog());
        titleRow.addView(addBtn);
        panel.addView(titleRow);

        listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        panel.addView(listBox, UiKit.gapTop(act, 8));
        render();
        return panel;
    }

    void render() {
        if (listBox == null) return;
        listBox.removeAllViews();
        boolean running = GuestService.ready && GuestService.running && !GuestService.stopping;
        UiKit.setBtnEnabled(probeAllBtn, running);

        // Reserved PTY control channel row
        LinearLayout ptyRow = new LinearLayout(act);
        ptyRow.setOrientation(LinearLayout.HORIZONTAL);
        ptyRow.setGravity(Gravity.CENTER_VERTICAL);
        ptyRow.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(act, 6), p.EDGE, UiKit.dp(act, 1)));
        ptyRow.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 8), UiKit.dp(act, 10), UiKit.dp(act, 8));
        ptyRow.addView(UiKit.mono(act, "127.0.0.1:39489 → 18089", 12, p.MUTED),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.8f));
        ptyRow.addView(UiKit.text(act, "系统 PTY 控制通道（保留，不可删除）", 12, p.MUTED, false),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2.2f));
        ptyRow.addView(UiKit.badge(act, running && GuestService.ptyReady ? "PTY 就绪" : "保留端口",
                p.INFO, UiKit.withAlpha(p.INFO, 30)));
        listBox.addView(ptyRow);

        for (PortForwardStore.Mapping m : store.list()) {
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(act, 6), p.EDGE, UiKit.dp(act, 1)));
            row.setPadding(UiKit.dp(act, 10), UiKit.dp(act, 8), UiKit.dp(act, 10), UiKit.dp(act, 8));

            LinearLayout col = new LinearLayout(act);
            col.setOrientation(LinearLayout.VERTICAL);
            String bindTag = m.lanExposed ? "0.0.0.0 (局域网)" : "127.0.0.1";
            col.addView(UiKit.mono(act, bindTag + ":" + m.hostPort + " → 客体:" + m.guestPort + "  (" + m.httpPath + ")", 12, p.FG));
            String rt = PortForwardStore.runtimeStatus(m, running);
            PortForwardStore.ProbeResult pr = probes.get(m.hostPort);
            String probeTxt = pr == null ? "未探测 HTTP" : pr.summary;
            col.addView(UiKit.text(act, m.label + " · " + rt + " · " + probeTxt, 11,
                    pr != null ? (pr.healthy ? p.ACCENT : p.WARN) : p.MUTED, false), UiKit.gapTop(act, 2));
            row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button openBtn = UiKit.button(act, p, "浏览器", UiKit.BtnStyle.ACCENT_OUTLINE, true);
            UiKit.setBtnEnabled(openBtn, running);
            openBtn.setOnClickListener(v -> {
                try {
                    String url = "http" + "://127.0.0.1:" + m.hostPort + m.httpPath;
                    act.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)));
                } catch (Exception e) {
                    Toast.makeText(act, "无法打开浏览器: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
            row.addView(openBtn, UiKit.gapEnd(act, 6));

            Button probeBtn = UiKit.button(act, p, "检测", UiKit.BtnStyle.SECONDARY, true);
            UiKit.setBtnEnabled(probeBtn, running);
            probeBtn.setOnClickListener(v -> probeOne(m));
            row.addView(probeBtn, UiKit.gapEnd(act, 6));

            if (m.hostPort != PortForwardStore.DEFAULT_HOST_WEB) {
                Button delBtn = UiKit.button(act, p, "删除", UiKit.BtnStyle.DANGER, true);
                delBtn.setOnClickListener(v -> confirmDelete(m));
                row.addView(delBtn);
            }
            listBox.addView(row, UiKit.gapTop(act, 6));
        }
    }

    private void probeOne(PortForwardStore.Mapping m) {
        bg.execute(() -> {
            PortForwardStore.ProbeResult pr = PortForwardStore.probeEndpoint(m, 2500);
            ui.post(() -> {
                probes.put(m.hostPort, pr);
                render();
                Toast.makeText(act, m.hostPort + " → " + pr.summary, Toast.LENGTH_SHORT).show();
            });
        });
    }

    void probeAll() {
        List<PortForwardStore.Mapping> items = store.list();
        bg.execute(() -> {
            for (PortForwardStore.Mapping m : items) {
                PortForwardStore.ProbeResult pr = PortForwardStore.probeEndpoint(m, 2500);
                ui.post(() -> {
                    probes.put(m.hostPort, pr);
                    render();
                });
            }
            ui.post(() -> Toast.makeText(act, "已完成全部 " + items.size() + " 条端口 HTTP 健康检测", Toast.LENGTH_SHORT).show());
        });
    }

    private void confirmDelete(PortForwardStore.Mapping m) {
        new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("删除端口映射 " + m.hostPort + " → " + m.guestPort + "？")
                .setMessage("删除后将在下次重启 Linux 虚拟机时释放该转发端口。")
                .setPositiveButton("删除", (d, w) -> {
                    try {
                        store.removeByHostPort(m.hostPort);
                        probes.remove(m.hostPort);
                        render();
                        if (onToastChanged != null) onToastChanged.run();
                    } catch (IOException e) {
                        Toast.makeText(act, "删除失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showAddDialog() {
        int[] sug = store.suggestNextPair();
        LinearLayout form = new LinearLayout(act);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(UiKit.dp(act, 18), UiKit.dp(act, 12), UiKit.dp(act, 18), UiKit.dp(act, 8));

        form.addView(UiKit.text(act, "Android 本机端口 (1024–65535，不可为 39489)", 12, p.MUTED, false));
        EditText hpEt = UiKit.input(act, p, String.valueOf(sug[0]), true);
        hpEt.setText(String.valueOf(sug[0]));
        form.addView(hpEt, UiKit.gapTop(act, 4));

        form.addView(UiKit.text(act, "客体 UML 端口 (容器 -p 需映射到此端口，不可为 18089)", 12, p.MUTED, false), UiKit.gapTop(act, 8));
        EditText gpEt = UiKit.input(act, p, String.valueOf(sug[1]), true);
        gpEt.setText(String.valueOf(sug[1]));
        form.addView(gpEt, UiKit.gapTop(act, 4));

        form.addView(UiKit.text(act, "服务名称 / 归属备注", 12, p.MUTED, false), UiKit.gapTop(act, 8));
        EditText labelEt = UiKit.input(act, p, "例如：Uptime Kuma / Memos / 第二站点", false);
        form.addView(labelEt, UiKit.gapTop(act, 4));

        form.addView(UiKit.text(act, "HTTP 健康检查路径", 12, p.MUTED, false), UiKit.gapTop(act, 8));
        EditText pathEt = UiKit.input(act, p, "/", true);
        pathEt.setText("/");
        form.addView(pathEt, UiKit.gapTop(act, 4));

        CheckBox lanCb = new CheckBox(act);
        lanCb.setText("开放到局域网 (0.0.0.0) — 默认关闭，开启后同 Wi-Fi 设备可访问");
        lanCb.setTextColor(p.WARN);
        lanCb.setTextSize(12);
        form.addView(lanCb, UiKit.gapTop(act, 8));

        new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("添加动态端口转发")
                .setView(form)
                .setPositiveButton("保存映射", (d, w) -> {
                    int hp, gp;
                    try {
                        hp = Integer.parseInt(hpEt.getText().toString().trim());
                        gp = Integer.parseInt(gpEt.getText().toString().trim());
                    } catch (NumberFormatException e) {
                        Toast.makeText(act, "端口必须为数字", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    boolean lan = lanCb.isChecked();
                    String lbl = labelEt.getText().toString().trim();
                    String path = pathEt.getText().toString().trim();
                    if (lan) {
                        new AlertDialog.Builder(act, p.dialogTheme)
                                .setTitle("确认开放局域网监听？")
                                .setMessage("端口 " + hp + " 将监听 0.0.0.0，同一 Wi-Fi 下其他设备可直接访问该容器服务。请确保服务本身具备鉴权。")
                                .setPositiveButton("确认开启", (d2, w2) -> commitAdd(hp, gp, lbl, path, true))
                                .setNegativeButton("改回仅本机", (d2, w2) -> commitAdd(hp, gp, lbl, path, false))
                                .show();
                    } else {
                        commitAdd(hp, gp, lbl, path, false);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void commitAdd(int hp, int gp, String lbl, String path, boolean lan) {
        try {
            String err = store.addOrUpdate(hp, gp, lbl, "", path, lan);
            if (err != null) {
                Toast.makeText(act, err, Toast.LENGTH_LONG).show();
                return;
            }
            render();
            Toast.makeText(act, GuestService.idle()
                    ? "已保存映射 " + hp + " → " + gp + "（启动 Linux 后生效）"
                    : "已保存映射 " + hp + " → " + gp + "（需重启 Linux 后生效）", Toast.LENGTH_LONG).show();
            if (onToastChanged != null) onToastChanged.run();
        } catch (IOException e) {
            Toast.makeText(act, "保存失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }
}

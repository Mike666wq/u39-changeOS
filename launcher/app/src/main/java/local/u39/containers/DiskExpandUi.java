package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * 1.4 Modular Settings UI for Offline Data Disk Expansion & Undo Rollback.
 */
final class DiskExpandUi {
    private final Activity activity;
    private final ThemePalette p;
    private final GuestFiles files;
    private final ExecutorService bg;
    private final Handler ui;
    private final Runnable onChanged;

    private TextView statusTv;
    private Button expandBtn, rollbackBtn, discardUndoBtn;
    private volatile boolean busy;

    DiskExpandUi(Activity activity, ThemePalette p, GuestFiles files,
                 ExecutorService bg, Handler ui, Runnable onChanged) {
        this.activity = activity;
        this.p = p;
        this.files = files;
        this.bg = bg;
        this.ui = ui;
        this.onChanged = onChanged;
    }

    LinearLayout buildSection() {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);

        statusTv = UiKit.text(activity, "数据盘容量检查中…", 12, p.MUTED, false);
        box.addView(statusTv, UiKit.gapTop(activity, 6));

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);

        expandBtn = UiKit.button(activity, p, "扩容数据盘", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        expandBtn.setOnClickListener(v -> showExpandDialog());
        row.addView(expandBtn, UiKit.gapEnd(activity, 6));

        rollbackBtn = UiKit.button(activity, p, "回退撤销副本", UiKit.BtnStyle.DANGER, true);
        rollbackBtn.setOnClickListener(v -> confirmRollback());
        row.addView(rollbackBtn, UiKit.gapEnd(activity, 6));

        discardUndoBtn = UiKit.button(activity, p, "清理撤销副本", UiKit.BtnStyle.SECONDARY, true);
        discardUndoBtn.setOnClickListener(v -> confirmDiscardUndo());
        row.addView(discardUndoBtn);

        box.addView(row, UiKit.gapTop(activity, 6));
        refresh();
        return box;
    }

    void refresh() {
        if (statusTv == null) return;
        boolean hasDisk = files.validDisk();
        long cur = files.diskSize();
        boolean hasUndo = files.hasUndo();
        long undoSize = files.undoDiskSize();

        StringBuilder sb = new StringBuilder();
        sb.append("当前数据盘：").append(hasDisk ? GuestFiles.formatDiskSize(cur) : "首次启动时自动创建 (2 GiB)");
        sb.append(" · 可用空间：").append(GuestFiles.formatDiskSize(files.home.getUsableSpace()));
        if (hasUndo) {
            sb.append("\n保留撤销副本 data.img.undo (").append(GuestFiles.formatDiskSize(undoSize)).append(")，停机后可回退或清理");
        }
        statusTv.setText(sb.toString());
        boolean vmActive = GuestService.running || GuestService.starting || GuestService.busy;
        rollbackBtn.setVisibility(hasUndo ? View.VISIBLE : View.GONE);
        discardUndoBtn.setVisibility(hasUndo ? View.VISIBLE : View.GONE);
        UiKit.setBtnEnabled(expandBtn, !busy && !vmActive && hasDisk,
                busy ? "扩容中…" : (vmActive ? "停机后可扩容" : "扩容数据盘"));
        UiKit.setBtnEnabled(rollbackBtn, !busy && !vmActive);
        UiKit.setBtnEnabled(discardUndoBtn, !busy && !vmActive);
    }

    private void showExpandDialog() {
        if (busy) { toast("正在执行数据盘扩容，请稍候"); return; }
        if (GuestService.running) {
            toast("请先关闭 Linux 后再执行离线数据盘扩容");
            return;
        }
        if (!files.validDisk()) {
            toast("尚未初始化 data.img，请先启动一次 Linux");
            return;
        }
        long current = files.diskSize();
        List<Long> options = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (long preset : DiskExpander.TARGET_PRESETS) {
            if (preset > current) {
                options.add(preset);
                labels.add(GuestFiles.formatDiskSize(current) + " → " + GuestFiles.formatDiskSize(preset)
                        + "（需额外可用空间 ≥ " + GuestFiles.formatDiskSize(preset + DiskExpander.SPACE_RESERVE_BYTES) + "）");
            }
        }
        if (options.isEmpty()) {
            toast("当前数据盘已达预设上限 (" + GuestFiles.formatDiskSize(current) + ")");
            return;
        }

        // Probe offline ext4 tools on background thread before presenting action
        bg.execute(() -> {
            DiskExpander.Capability cap = DiskExpander.probeCapability(files.libs);
            ui.post(() -> {
                if (!cap.ready) {
                    new AlertDialog.Builder(activity)
                            .setTitle("已阻止扩容（缺少离线 ext4 工具）")
                            .setMessage("检测到当前环境缺少可用的离线 ext4 检查或扩容工具，已严格阻止扩容，不会仅修改文件长度：\n\n" + cap.detail)
                            .setPositiveButton("确定", null)
                            .show();
                    return;
                }
                final int[] selected = {0};
                String undoHint = files.undo().exists()
                        ? "\n注意：已存在旧的 data.img.undo，确认后将覆盖为本次扩容前的原盘副本。" : "";
                new AlertDialog.Builder(activity)
                        .setTitle("离线数据盘扩容（仅扩不缩）")
                        .setSingleChoiceItems(labels.toArray(new String[0]), 0, (d, which) -> selected[0] = which)
                        .setPositiveButton("在副本上校验并扩容", (d, w) -> {
                            long target = options.get(selected[0]);
                            confirmAndRunExpand(current, target, cap.detail + undoHint);
                        })
                        .setNegativeButton("取消", null)
                        .show();
            });
        });
    }

    private void confirmAndRunExpand(long current, long target, String detail) {
        new AlertDialog.Builder(activity)
                .setTitle("确认扩容 " + GuestFiles.formatDiskSize(current) + " → " + GuestFiles.formatDiskSize(target))
                .setMessage("安全流程：\n1. 先在隔离副本上复制并扩展容量\n2. 执行 e2fsck -f -p → resize2fs → e2fsck -f -n 完整只读校验\n3. 校验全部通过后保留 data.img.undo 并原子切换\n\n建议扩容前先导出一次完整环境备份（.zip）。\n工具就绪：" + detail)
                .setPositiveButton("开始扩容", (d, w) -> runExpand(target))
                .setNegativeButton("取消", null)
                .show();
    }

    private void runExpand(long targetBytes) {
        if (GuestService.running) {
            toast("Linux 正在运行，已取消扩容");
            return;
        }
        busy = true;
        refresh();
        toast("开始离线扩容数据盘，请勿退出应用…");
        bg.execute(() -> {
            try {
                DiskExpander.ExpandResult res = DiskExpander.expandDisk(
                        files, targetBytes, true,
                        step -> ui.post(() -> { if (statusTv != null) statusTv.setText("扩容中：" + step); }));
                ui.post(() -> {
                    busy = false;
                    refresh();
                    if (onChanged != null) onChanged.run();
                    new AlertDialog.Builder(activity)
                            .setTitle("数据盘扩容完成")
                            .setMessage("已完成离线 ext4 扩容并校验通过：\n• 原容量：" + GuestFiles.formatDiskSize(res.oldBytes)
                                    + "\n• 新容量：" + GuestFiles.formatDiskSize(res.newBytes)
                                    + "\n• 回退保护：已保留 data.img.undo，启动验证服务正常后可手动清理以释放空间。")
                            .setPositiveButton("确定", null)
                            .show();
                });
            } catch (IOException e) {
                ui.post(() -> {
                    busy = false;
                    refresh();
                    new AlertDialog.Builder(activity)
                            .setTitle("扩容未执行 / 已安全回退")
                            .setMessage("原数据盘未受影响：\n" + e.getMessage())
                            .setPositiveButton("确定", null)
                            .show();
                });
            }
        });
    }

    private void confirmRollback() {
        if (GuestService.running) { toast("请先关闭 Linux 后再回退"); return; }
        new AlertDialog.Builder(activity)
                .setTitle("回退到撤销副本")
                .setMessage("将用 data.img.undo (" + GuestFiles.formatDiskSize(files.undoDiskSize()) + ") 替换当前 data.img。确认继续？")
                .setPositiveButton("确认回退", (d, w) -> bg.execute(() -> {
                    try {
                        DiskExpander.rollbackUndo(files);
                        ui.post(() -> {
                            refresh();
                            if (onChanged != null) onChanged.run();
                            toast("已回退到原数据盘");
                        });
                    } catch (IOException e) {
                        ui.post(() -> toast("回退失败: " + e.getMessage()));
                    }
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDiscardUndo() {
        if (GuestService.running) { toast("请先关闭 Linux 后再清理"); return; }
        new AlertDialog.Builder(activity)
                .setTitle("清理撤销副本")
                .setMessage("确认当前数据盘运行正常？删除 data.img.undo 可释放约 " + GuestFiles.formatDiskSize(files.undoDiskSize()) + " 空间。")
                .setPositiveButton("确认清理", (d, w) -> bg.execute(() -> {
                    try {
                        DiskExpander.discardUndo(files);
                        ui.post(() -> {
                            refresh();
                            if (onChanged != null) onChanged.run();
                            toast("已清理撤销副本");
                        });
                    } catch (IOException e) {
                        ui.post(() -> toast("清理失败: " + e.getMessage()));
                    }
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    private void toast(String msg) {
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
    }
}

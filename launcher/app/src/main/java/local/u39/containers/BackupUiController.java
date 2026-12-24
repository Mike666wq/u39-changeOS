package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import java.io.*;
import java.util.*;
import java.util.concurrent.ExecutorService;

/**
 * v6.6 Extracted Backup, Streaming AES-256-GCM Encryption, Scoped/Global Restore &
 * global_backup.undo UI Controller (decoupled from MainActivity).
 */
final class BackupUiController {
    interface Host {
        InstanceContext activeInstanceContext();
        Map<String, String> collectBackupSettings();
        void applyRestoredSettings(Map<String, String> settings);
        void rebindActiveInstance();
        void refreshInstancesUi();
        void syncGlobalActionButtons();
        String appVersionName();
        long appVersionCode();
        void toast(String msg);
        void showTextDialog(String title, String body);
        void pickFile(int requestCode);
    }

    private final Activity act;
    private final ThemePalette p;
    private final SharedPreferences prefs;
    private final ExecutorService bg;
    private final Handler ui;
    private final Host host;
    private final int reqExportBackup;
    private final int reqImportBackup;

    private BackupManager.BackupScope pendingScope = BackupManager.BackupScope.INSTANCE;
    private char[] pendingPassphrase;

    BackupUiController(Activity act, ThemePalette p, SharedPreferences prefs,
                       ExecutorService bg, Handler ui, Host host,
                       int reqExportBackup, int reqImportBackup) {
        this.act = act;
        this.p = p;
        this.prefs = prefs;
        this.bg = bg;
        this.ui = ui;
        this.host = host;
        this.reqExportBackup = reqExportBackup;
        this.reqImportBackup = reqImportBackup;
    }

    /** Pure-Java helper for unit testing default archive naming. */
    static String defaultArchiveFileName(String instanceId, BackupManager.BackupScope scope, boolean encrypted) {
        String id = (instanceId == null || instanceId.trim().isEmpty()) ? "default" : instanceId.trim();
        BackupManager.BackupScope sc = scope == null ? BackupManager.BackupScope.INSTANCE : scope;
        return "u39-" + id + "-" + sc.name().toLowerCase(Locale.ROOT) + (encrypted ? ".u39enc" : ".zip");
    }

    void startExport() {
        if (!GuestService.idle()) { host.toast("请先关闭 Linux 虚拟机后再导出备份"); return; }
        InstanceContext ctx = host.activeInstanceContext();
        String[] labels = {
                "实例完整备份 · 「" + ctx.displayName + "」（含 data.img 业务数据 + 项目 + 配置）",
                "仅项目与配置备份 · 「" + ctx.displayName + "」（轻量，不含 data.img）",
                "全局多实例备份（含全部实例 data.img、项目、端口映射与注册表）"
        };
        BackupManager.BackupScope[] scopes = {
                BackupManager.BackupScope.INSTANCE,
                BackupManager.BackupScope.PROJECTS_ONLY,
                BackupManager.BackupScope.GLOBAL
        };
        new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("选择导出备份类型（当前实例：" + ctx.displayName + "）")
                .setItems(labels, (d, idx) -> {
                    pendingScope = scopes[idx];
                    promptEncryptionAndCreate(ctx);
                })
                .setNegativeButton("取消", null).show();
    }

    /** Pure-Java helper for building the export encryption prompt message. */
    static String buildExportEncryptionPromptMessage(boolean hasEnvSecrets) {
        String base = "支持大体积 data.img 零 OOM 流式加密。留空则导出普通 ZIP 归档。";
        if (hasEnvSecrets) {
            return base + "\n\n注意：当前备份包含 .env 敏感配置，建议设置口令导出 .u39enc 加密包。";
        }
        return base;
    }

    private void promptEncryptionAndCreate(InstanceContext ctx) {
        boolean hasEnv = (pendingScope == BackupManager.BackupScope.GLOBAL)
                ? ComposeEnvStore.hasAnyEnvFileInHome(act.getFilesDir())
                : new ComposeEnvStore(ctx.instanceDir).hasAnyEnvFile();
        EditText pwdInput = new EditText(act);
        pwdInput.setHint("留空导出标准 .zip；输入至少 6 位口令导出 AES-256-GCM 加密 .u39enc");
        pwdInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("可选：流式 AES-256-GCM 加密保护")
                .setMessage(buildExportEncryptionPromptMessage(hasEnv))
                .setView(pwdInput)
                .setPositiveButton("选择保存位置", (d, w) -> {
                    String pw = pwdInput.getText().toString();
                    if (!pw.isEmpty() && pw.length() < BackupEncryption.MIN_PASSPHRASE_LEN) {
                        host.toast("加密口令至少需要 " + BackupEncryption.MIN_PASSPHRASE_LEN + " 位字符");
                        return;
                    }
                    pendingPassphrase = pw.isEmpty() ? null : pw.toCharArray();
                    String defaultName = defaultArchiveFileName(ctx.instanceId, pendingScope, pendingPassphrase != null);
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType(pendingPassphrase != null ? "application/octet-stream" : "application/zip");
                    i.putExtra(Intent.EXTRA_TITLE, defaultName);
                    act.startActivityForResult(i, reqExportBackup);
                })
                .setNegativeButton("取消", null).show();
    }

    void startImport() {
        if (!GuestService.idle()) { host.toast("请先关闭 Linux 虚拟机后再导入备份"); return; }
        InstanceContext ctx = host.activeInstanceContext();
        new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("导入备份包 (.zip / .u39enc)")
                .setMessage("支持标准 .zip 与流式 AES-256-GCM 加密 .u39enc 备份包。导入前将执行 SHA-256 完整性校验与内容预览，再由您确认「恢复到当前实例（" + ctx.displayName + "）」或「恢复为新实例」。")
                .setPositiveButton("选择备份包", (d, w) -> host.pickFile(reqImportBackup))
                .setNegativeButton("取消", null).show();
    }

    void refreshGlobalUndoUi(TextView infoTv, Button rollbackBtn, Button clearBtn, boolean vmStopped) {
        if (infoTv == null) return;
        File home = act.getFilesDir();
        boolean hasUndo = BackupManager.hasGlobalUndo(home);
        if (!hasUndo) {
            infoTv.setText("全局撤销副本：无（执行全局多实例恢复后自动生成）");
            UiKit.setBtnEnabled(rollbackBtn, false);
            UiKit.setBtnEnabled(clearBtn, false);
        } else {
            long sz = BackupManager.globalUndoSizeBytes(home);
            infoTv.setText("全局撤销副本：已保留（约 " + GuestFiles.formatDiskSize(sz) + "，可回退或清理释放空间）");
            UiKit.setBtnEnabled(rollbackBtn, vmStopped);
            UiKit.setBtnEnabled(clearBtn, vmStopped);
        }
    }

    void confirmRollbackGlobalUndo() {
        if (!GuestService.idle()) { host.toast("请先关闭 Linux 虚拟机后再回退全局撤销副本"); return; }
        new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("回退上次全局多实例恢复")
                .setMessage("将从 global_backup.undo 还原上次全局恢复前的全部实例数据盘、项目与端口映射，并移除该撤销副本。确认继续？")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认回退", (d, w) -> bg.execute(() -> {
                    try {
                        BackupManager.rollbackGlobalUndo(act.getFilesDir());
                        ui.post(() -> {
                            host.rebindActiveInstance();
                            host.refreshInstancesUi();
                            host.toast("已回退至上次全局恢复前的环境");
                        });
                    } catch (Exception ex) {
                        ui.post(() -> host.showTextDialog("回退失败", String.valueOf(ex.getMessage())));
                    }
                }))
                .show();
    }

    void confirmClearGlobalUndo() {
        if (!GuestService.idle()) { host.toast("请先关闭 Linux 虚拟机后再清理撤销副本"); return; }
        long sz = BackupManager.globalUndoSizeBytes(act.getFilesDir());
        new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("清理全局撤销副本")
                .setMessage("确认永久删除 global_backup.undo（约释放 " + GuestFiles.formatDiskSize(sz) + "）？删除后将无法再回退上次全局恢复，但可执行新的全局恢复。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确认清理", (d, w) -> bg.execute(() -> {
                    BackupManager.clearGlobalUndo(act.getFilesDir());
                    ui.post(() -> {
                        host.syncGlobalActionButtons();
                        host.toast("已清理全局撤销副本");
                    });
                }))
                .show();
    }

    void handleExportResult(Uri uri) {
        final char[] encPwd = pendingPassphrase;
        pendingPassphrase = null;
        final BackupManager.BackupScope scope = pendingScope;
        host.toast(encPwd != null ? "正在打包、回读校验并流式 AES-256-GCM 加密，请稍候…" : "正在打包并回读校验完整环境，请稍候…");
        bg.execute(() -> {
            File localZip = new File(act.getFilesDir(), "export-staging.zip");
            File localEnc = new File(act.getFilesDir(), "export-staging.u39enc");
            try {
                InstanceContext ctx = host.activeInstanceContext();
                BackupManager bm = BackupManager.forContext(ctx);
                BackupManager.ExportResult er = bm.exportScoped(localZip, scope, ctx,
                        host.collectBackupSettings(), host.appVersionName(), (int) host.appVersionCode());
                File srcFile = localZip;
                if (encPwd != null) {
                    BackupEncryption.encryptFile(localZip, localEnc, encPwd);
                    srcFile = localEnc;
                }
                try (InputStream in = new BufferedInputStream(new FileInputStream(srcFile), 262144);
                     OutputStream out = act.getContentResolver().openOutputStream(uri, "w")) {
                    if (out == null) throw new IOException("无法写入目标位置");
                    byte[] buf = new byte[262144];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    out.flush();
                }
                String scopeLabel = scope.label + (encPwd != null ? " · AES-256-GCM 流式加密" : "");
                ui.post(() -> host.showTextDialog("备份导出成功（" + scopeLabel + "）",
                        "实例：" + ctx.displayName + " (" + ctx.instanceId + ")\n已打包 " + er.fileCount
                                + " 个文件并通过本地回读校验。\n明文归档 SHA-256: " + er.archiveSha256));
            } catch (Exception e) {
                ui.post(() -> host.showTextDialog("导出失败", String.valueOf(e.getMessage())));
            } finally {
                if (encPwd != null) Arrays.fill(encPwd, '\0');
                localZip.delete();
                localEnc.delete();
            }
        });
    }

    void handleImportResult(Uri uri) {
        host.toast("正在读取并校验备份包，请稍候…");
        bg.execute(() -> {
            File localRaw = new File(act.getFilesDir(), "import-staging.raw");
            File localZip = new File(act.getFilesDir(), "import-staging.zip");
            try {
                try (InputStream in = act.getContentResolver().openInputStream(uri);
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(localRaw), 262144)) {
                    if (in == null) throw new IOException("无法读取所选备份文件");
                    byte[] buf = new byte[262144];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                }
                if (BackupEncryption.isEncryptedFile(localRaw)) {
                    ui.post(() -> promptDecryptAndInspect(localRaw, localZip));
                    return;
                }
                if (!localRaw.renameTo(localZip)) {
                    throw new IOException("无法准备导入临时文件");
                }
                inspectAndPromptRestore(localZip);
            } catch (Exception e) {
                localRaw.delete();
                localZip.delete();
                ui.post(() -> host.showTextDialog("导入已拒绝（当前环境未修改）", String.valueOf(e.getMessage())));
            }
        });
    }

    private void promptDecryptAndInspect(File localRaw, File localZip) {
        EditText pwdInput = new EditText(act);
        pwdInput.setHint("请输入导出时设置的加密口令");
        pwdInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(act, p.dialogTheme)
                .setTitle("输入加密备份口令 (.u39enc)")
                .setMessage("检测到 AES-256-GCM 加密备份包，将执行流式解密与完整性校验。")
                .setView(pwdInput)
                .setPositiveButton("解密并校验", (d, w) -> {
                    char[] pwd = pwdInput.getText().toString().toCharArray();
                    host.toast("正在流式解密并校验备份包…");
                    bg.execute(() -> {
                        try {
                            BackupEncryption.decryptFile(localRaw, localZip, pwd);
                            localRaw.delete();
                            inspectAndPromptRestore(localZip);
                        } catch (Exception ex) {
                            localRaw.delete();
                            localZip.delete();
                            ui.post(() -> host.showTextDialog("解密或校验失败（当前环境未修改）", String.valueOf(ex.getMessage())));
                        } finally {
                            Arrays.fill(pwd, '\0');
                        }
                    });
                })
                .setNegativeButton("取消", (d, w) -> { localRaw.delete(); localZip.delete(); })
                .setOnCancelListener(d -> { localRaw.delete(); localZip.delete(); })
                .show();
    }

    private void inspectAndPromptRestore(File localZip) {
        try {
            InstanceContext ctx = host.activeInstanceContext();
            BackupManager bm = BackupManager.forContext(ctx);
            BackupManager.BackupPreview preview = bm.inspectArchive(localZip);
            ui.post(() -> {
                AlertDialog.Builder b = new AlertDialog.Builder(act, p.dialogTheme)
                        .setTitle("备份内容预览与恢复确认")
                        .setMessage(preview.summary)
                        .setNegativeButton("取消", (d, w) -> localZip.delete())
                        .setOnCancelListener(d -> localZip.delete());
                if (preview.scope != BackupManager.BackupScope.GLOBAL) {
                    b.setPositiveButton("恢复到当前实例（" + ctx.displayName + "）", (d, w) -> bg.execute(() -> {
                        try {
                            BackupManager.ImportResult ir = bm.importFromFile(localZip, false);
                            ui.post(() -> {
                                host.applyRestoredSettings(ir.settings);
                                host.rebindActiveInstance();
                                host.showTextDialog("备份恢复成功", "已恢复至当前实例「" + ctx.displayName + "」（"
                                        + ir.restoredProjects + " 个项目，来源版本 " + ir.sourceAppVersion + "）。"
                                        + (ir.createdUndo ? "\n已保留原实例撤销副本。" : ""));
                            });
                        } catch (Exception ex) {
                            ui.post(() -> host.showTextDialog("恢复失败（原实例未修改）", String.valueOf(ex.getMessage())));
                        } finally { localZip.delete(); }
                    }));
                    b.setNeutralButton("恢复为新实例", (d, w) -> bg.execute(() -> {
                        try {
                            InstanceStore store = new InstanceStore(act.getFilesDir());
                            int defCpus = GuestFiles.sanitizeCpus(prefs.getInt("vm_cpus", 2));
                            int defMem = GuestFiles.sanitizeMemMb(prefs.getInt("vm_mem_mb", 512));
                            BackupManager.ImportResult ir = bm.importAsNewInstance(localZip, store, null, defCpus, defMem);
                            ui.post(() -> {
                                host.refreshInstancesUi();
                                host.showTextDialog("已恢复为新实例", "新实例 ID：" + ir.targetInstanceId
                                        + "\n恢复项目：" + ir.restoredProjects + " 个（来源版本 " + ir.sourceAppVersion + "）\n可在「环境 → Linux 实例」中切换激活。");
                            });
                        } catch (Exception ex) {
                            ui.post(() -> host.showTextDialog("恢复为新实例失败", String.valueOf(ex.getMessage())));
                        } finally { localZip.delete(); }
                    }));
                } else {
                    b.setPositiveButton("恢复全部实例（覆盖当前所有实例）", (d, w) -> {
                        new AlertDialog.Builder(act, p.dialogTheme)
                                .setTitle("确认全局多实例恢复")
                                .setMessage("将替换当前全部实例的数据盘、注册表、项目与端口映射；原环境会自动备份至 global_backup.undo 以便回滚。确认继续？")
                                .setNegativeButton("取消", (d2, w2) -> localZip.delete())
                                .setOnCancelListener(d2 -> localZip.delete())
                                .setPositiveButton("确认恢复全部实例", (d2, w2) -> bg.execute(() -> {
                                    try {
                                        BackupManager.ImportResult ir = bm.importGlobal(localZip, false);
                                        ui.post(() -> {
                                            host.applyRestoredSettings(ir.settings);
                                            host.rebindActiveInstance();
                                            host.refreshInstancesUi();
                                            host.showTextDialog("全局多实例恢复成功", "已恢复全部实例（" + ir.restoredProjects
                                                    + " 个项目，来源版本 " + ir.sourceAppVersion + "）。"
                                                    + (ir.createdUndo ? "\n原环境已保留至 global_backup.undo。" : ""));
                                        });
                                    } catch (Exception ex) {
                                        ui.post(() -> host.showTextDialog("全局恢复失败（原环境未修改）", String.valueOf(ex.getMessage())));
                                    } finally { localZip.delete(); }
                                }))
                                .show();
                    });
                }
                b.show();
            });
        } catch (Exception e) {
            localZip.delete();
            ui.post(() -> host.showTextDialog("导入已拒绝（当前环境未修改）", String.valueOf(e.getMessage())));
        }
    }
}

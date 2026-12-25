package local.u39.containers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;
import java.util.Locale;

/**
 * v11.2.0 Redesigned Home Gateway Control Card & Modern Config Dialog.
 * - Clean 3-mode architecture: EASYTIER_VPN (default), EASYTIER_NOTUN, SSH_TUNNEL.
 * - 2x2 rounded status tiles, live peer pills, selectable mode cards, inline secret reveal,
 *   and collapsible advanced network parameters.
 */
final class HomeGatewayUi {
    private HomeGatewayUi() { }

    static View buildCard(Context ctx, ThemePalette p, Handler ui, Runnable onChanged) {
        HomeGatewayManager hgm = HomeGatewayManager.shared();
        HomeGatewayStore.Config cfg = hgm.config();
        boolean running = hgm.isRunning();
        boolean starting = hgm.isStarting();
        HomeGatewayManager.Presence pres = hgm.presence();

        LinearLayout card = UiKit.panel(ctx, p);

        // Header row
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(UiKit.text(ctx, "回家网关", 15, p.FG, true));
        titleCol.addView(UiKit.text(ctx, cfg.mode.label + " · " + cfg.gatewayLanIp + " / " + cfg.gatewayEtIp, 10, p.MUTED, false));
        top.addView(titleCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        int pCol = pres == HomeGatewayManager.Presence.HOME_LAN ? p.SUCCESS
                : (pres == HomeGatewayManager.Presence.AWAY ? p.INFO : p.MUTED);
        top.addView(UiKit.badge(ctx, pres.label, pCol, UiKit.withAlpha(pCol, 28)), UiKit.gapEnd(ctx, 6));

        int sCol = running ? p.SUCCESS : (starting ? p.WARN : p.MUTED);
        String sLbl = running ? "运行中" : (starting ? "启动中…" : "已停止");
        top.addView(UiKit.badge(ctx, sLbl, sCol, UiKit.withAlpha(sCol, 28)));
        card.addView(top);

        // 2x2 compact rounded status tiles
        String modeHint = cfg.mode == HomeGatewayStore.Mode.EASYTIER_VPN
                ? "接管整机 App 与 DNS"
                : (cfg.mode == HomeGatewayStore.Mode.EASYTIER_NOTUN ? "不占 VPN 槽位" : "经公网 SSH 转发");
        String tunnelVal;
        int tunnelCol = p.FG;
        if (running && cfg.mode == HomeGatewayStore.Mode.EASYTIER_VPN && hgm.isVpnActive()) {
            long[] st = hgm.vpnStats();
            if (st != null && st.length >= 4) {
                tunnelVal = "↑" + formatBytes(st[1]) + " / ↓" + formatBytes(st[3]);
            } else {
                tunnelVal = "tun0 已接管";
            }
            tunnelCol = p.SUCCESS;
        } else if (running) {
            tunnelVal = ":" + cfg.mihomoPort + " / :" + cfg.localSocksPort;
            tunnelCol = p.SUCCESS;
        } else {
            tunnelVal = "待启动";
            tunnelCol = p.MUTED;
        }

        boolean binsReady = hgm.hasEasyTierBin() && hgm.hasVpnTunnelLib();
        String secVal;
        int secCol;
        if (cfg.mode == HomeGatewayStore.Mode.SSH_TUNNEL) {
            secVal = "复用 SSH 密钥库";
            secCol = p.INFO;
        } else if (!hgm.hasSecret()) {
            secVal = "未填写网络密钥";
            secCol = p.WARN;
        } else if (!binsReady) {
            secVal = "密钥已存 · 缺组件";
            secCol = p.WARN;
        } else {
            secVal = "KeyStore · 组件就绪";
            secCol = p.SUCCESS;
        }

        String linkVal = (cfg.autoProxyXiaoA ? "小 A 自动" : "小 A 直连")
                + " · SSH 兜底"
                + (cfg.autoProxyUml ? " · UML 注入" : "");

        LinearLayout gridRow1 = new LinearLayout(ctx);
        gridRow1.setOrientation(LinearLayout.HORIZONTAL);
        gridRow1.addView(statusTile(ctx, p, "当前模式", cfg.mode.label, modeHint, p.ACCENT),
                tileLp(ctx, true));
        gridRow1.addView(statusTile(ctx, p, "隧道与流量", tunnelVal,
                "HTTP :" + cfg.mihomoPort + " · PAC :" + cfg.pacPort, tunnelCol),
                tileLp(ctx, false));
        card.addView(gridRow1, UiKit.gapTop(ctx, 10));

        LinearLayout gridRow2 = new LinearLayout(ctx);
        gridRow2.setOrientation(LinearLayout.HORIZONTAL);
        gridRow2.addView(statusTile(ctx, p, "安全与组件", secVal,
                "EasyTier 2.6.4 + Mihomo", secCol),
                tileLp(ctx, true));
        gridRow2.addView(statusTile(ctx, p, "生态联动", linkVal,
                "SOCKS5 127.0.0.1:" + cfg.localSocksPort, p.FG),
                tileLp(ctx, false));
        card.addView(gridRow2, UiKit.gapTop(ctx, 6));

        // Error banner (only when present)
        if (!hgm.lastError().isEmpty()) {
            LinearLayout errBox = new LinearLayout(ctx);
            errBox.setOrientation(LinearLayout.HORIZONTAL);
            errBox.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 7), UiKit.dp(ctx, 10), UiKit.dp(ctx, 7));
            errBox.setBackground(UiKit.roundBg(UiKit.withAlpha(p.ERROR, 26),
                    UiKit.dp(ctx, 8), UiKit.withAlpha(p.ERROR, 90), UiKit.dp(ctx, 1)));
            errBox.addView(UiKit.text(ctx, "⚠ " + hgm.lastError(), 10, p.ERROR, true));
            card.addView(errBox, UiKit.gapTop(ctx, 8));
        }

        // Actions row
        LinearLayout acts = new LinearLayout(ctx);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        Button toggleBtn = UiKit.button(ctx, p,
                running ? "停止回家网关" : (starting ? "启动中…" : "一键启动"),
                running ? UiKit.BtnStyle.DANGER : UiKit.BtnStyle.PRIMARY, true);
        UiKit.setBtnEnabled(toggleBtn, !starting);
        toggleBtn.setOnClickListener(v -> {
            if (running) {
                hgm.stopAsync(() -> ui.post(() -> {
                    Toast.makeText(ctx, "已停止回家网关", Toast.LENGTH_SHORT).show();
                    if (onChanged != null) onChanged.run();
                }));
            } else {
                Runnable afterStart = () -> ui.post(() -> {
                    if (hgm.isRunning()) {
                        Toast.makeText(ctx, "回家网关已启动 (" + cfg.mode.label + ")", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(ctx, "启动失败: " + hgm.lastError(), Toast.LENGTH_LONG).show();
                    }
                    if (onChanged != null) onChanged.run();
                });
                if (ctx instanceof Activity) {
                    hgm.startWithActivity((Activity) ctx, afterStart);
                } else {
                    hgm.startAsync(afterStart);
                }
            }
        });
        acts.addView(toggleBtn, UiKit.gapEnd(ctx, 6));

        Button cfgBtn = UiKit.button(ctx, p, "配置", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        cfgBtn.setOnClickListener(v -> showConfigDialog(ctx, p, onChanged));
        acts.addView(cfgBtn, UiKit.gapEnd(ctx, 6));

        Button copyProxyBtn = UiKit.button(ctx, p, "复制代理", UiKit.BtnStyle.SECONDARY, true);
        copyProxyBtn.setOnClickListener(v -> {
            String txt = "http://127.0.0.1:" + cfg.mihomoPort;
            copy(ctx, "u39-proxy", txt);
            Toast.makeText(ctx, "已复制 HTTP 代理: " + txt, Toast.LENGTH_SHORT).show();
        });
        acts.addView(copyProxyBtn, UiKit.gapEnd(ctx, 6));

        Button copyUmlBtn = UiKit.button(ctx, p, "UML 命令", UiKit.BtnStyle.SECONDARY, true);
        copyUmlBtn.setOnClickListener(v -> {
            String cmd = "export http_proxy=http://10.0.2.2:" + cfg.mihomoPort
                    + " https_proxy=http://10.0.2.2:" + cfg.mihomoPort
                    + " no_proxy=127.0.0.1,localhost,192.168.31.0/24,10.144.144.0/24";
            copy(ctx, "u39-uml-proxy", cmd);
            Toast.makeText(ctx, "已复制 UML 代理环境变量（在 UML 终端粘贴生效）", Toast.LENGTH_LONG).show();
        });
        acts.addView(copyUmlBtn, UiKit.gapEnd(ctx, 6));

        Button logBtn = UiKit.button(ctx, p, "日志", UiKit.BtnStyle.GHOST, true);
        logBtn.setOnClickListener(v -> new AlertDialog.Builder(ctx)
                .setTitle("回家网关日志（已脱敏）")
                .setMessage(hgm.logsSnapshot())
                .setPositiveButton("复制", (d, w) -> {
                    copy(ctx, "u39-hg-logs", hgm.logsSnapshot());
                    Toast.makeText(ctx, "已复制日志", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("关闭", null)
                .show());
        acts.addView(logBtn);
        card.addView(UiKit.scrollableRow(ctx, acts), UiKit.gapTop(ctx, 10));

        // Live peers list with rounded rows & status pills
        List<HomeGatewayStore.MeshPeer> peers = hgm.latestPeers();
        if (!peers.isEmpty()) {
            LinearLayout peerHead = new LinearLayout(ctx);
            peerHead.setOrientation(LinearLayout.HORIZONTAL);
            peerHead.setGravity(Gravity.CENTER_VERTICAL);
            peerHead.addView(UiKit.text(ctx, "实时组网节点 (" + peers.size() + ")", 11, p.MUTED, true));
            card.addView(peerHead, UiKit.gapTop(ctx, 10));

            for (HomeGatewayStore.MeshPeer mp : peers) {
                int cCol = mp.isLocal() ? p.ACCENT : (mp.isP2p() ? p.SUCCESS : p.WARN);
                String pillTxt = mp.isLocal()
                        ? "本机"
                        : (mp.isP2p() ? ("P2P " + mp.latencyMs + "ms · " + mp.loss)
                        : ("中转 " + mp.latencyMs + "ms"));

                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 6), UiKit.dp(ctx, 10), UiKit.dp(ctx, 6));
                row.setBackground(UiKit.roundBg(p.dark ? UiKit.withAlpha(p.BG, 160) : p.CARD,
                        UiKit.dp(ctx, 7), p.EDGE, UiKit.dp(ctx, 1)));

                row.addView(UiKit.dot(ctx, cCol, 7, 8));

                LinearLayout nameCol = new LinearLayout(ctx);
                nameCol.setOrientation(LinearLayout.HORIZONTAL);
                nameCol.setGravity(Gravity.CENTER_VERTICAL);
                String name = mp.hostname.isEmpty() ? mp.ipv4 : mp.hostname;
                nameCol.addView(UiKit.text(ctx, name, 11, p.FG, true), UiKit.gapEnd(ctx, 6));
                nameCol.addView(UiKit.mono(ctx, mp.ipv4, 9, p.MUTED));
                row.addView(nameCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                row.addView(UiKit.badge(ctx, pillTxt, cCol, UiKit.withAlpha(cCol, 28)));
                card.addView(row, UiKit.gapTop(ctx, 4));
            }
        }
        return card;
    }

    private static LinearLayout.LayoutParams tileLp(Context ctx, boolean startCol) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        if (startCol) lp.setMarginEnd(UiKit.dp(ctx, 6));
        return lp;
    }

    private static View statusTile(Context ctx, ThemePalette p, String label, String value,
                                   String sub, int valueColor) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
        box.setBackground(UiKit.roundBg(p.dark ? UiKit.withAlpha(p.BG, 180) : p.CARD,
                UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
        box.addView(UiKit.text(ctx, label, 9, p.MUTED, true));
        TextView valTv = UiKit.text(ctx, value, 12, valueColor, true);
        valTv.setSingleLine(true);
        valTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        box.addView(valTv, UiKit.gapTop(ctx, 2));
        TextView subTv = UiKit.mono(ctx, sub, 8, p.MUTED);
        subTv.setSingleLine(true);
        subTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        box.addView(subTv, UiKit.gapTop(ctx, 1));
        return box;
    }

    static void showConfigDialog(Context ctx, ThemePalette p, Runnable onSaved) {
        HomeGatewayManager hgm = HomeGatewayManager.shared();
        HomeGatewayStore.Config cfg = hgm.config();
        HomeGatewayStore.Config defs = HomeGatewayStore.Config.defaults();

        ScrollView sv = new ScrollView(ctx);
        sv.setBackgroundColor(p.BG);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 14), UiKit.dp(ctx, 16), UiKit.dp(ctx, 14));

        // Section 1: 3 selectable mode cards
        body.addView(UiKit.text(ctx, "运行模式", 12, p.FG, true));
        final HomeGatewayStore.Mode[] selectedMode = new HomeGatewayStore.Mode[]{cfg.mode};
        final HomeGatewayStore.Mode[] modes = new HomeGatewayStore.Mode[]{
                HomeGatewayStore.Mode.EASYTIER_VPN,
                HomeGatewayStore.Mode.EASYTIER_NOTUN,
                HomeGatewayStore.Mode.SSH_TUNNEL
        };
        final String[] badges = new String[]{"推荐", "不占 VPN", "应急"};
        final int[] badgeColors = new int[]{p.SUCCESS, p.INFO, p.WARN};
        final LinearLayout[] modeCards = new LinearLayout[modes.length];
        final TextView[] modeDots = new TextView[modes.length];

        Runnable syncModeCards = () -> {
            for (int i = 0; i < modes.length; i++) {
                boolean active = selectedMode[0] == modes[i];
                int border = active ? p.ACCENT : p.EDGE;
                int bg = active ? UiKit.withAlpha(p.ACCENT, p.dark ? 32 : 18) : p.CARD;
                int stroke = active ? UiKit.dp(ctx, 2) : UiKit.dp(ctx, 1);
                modeCards[i].setBackground(UiKit.roundBg(bg, UiKit.dp(ctx, 10), border, stroke));
                modeDots[i].setText(active ? "●" : "○");
                modeDots[i].setTextColor(active ? p.ACCENT : p.MUTED);
            }
        };

        for (int i = 0; i < modes.length; i++) {
            final HomeGatewayStore.Mode m = modes[i];
            LinearLayout mCard = new LinearLayout(ctx);
            mCard.setOrientation(LinearLayout.HORIZONTAL);
            mCard.setGravity(Gravity.CENTER_VERTICAL);
            mCard.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 10), UiKit.dp(ctx, 12), UiKit.dp(ctx, 10));

            TextView dot = UiKit.text(ctx, "○", 14, p.MUTED, true);
            dot.setPadding(0, 0, UiKit.dp(ctx, 10), 0);
            mCard.addView(dot);

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout titleRow = new LinearLayout(ctx);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            titleRow.addView(UiKit.text(ctx, m.label, 12, p.FG, true), UiKit.gapEnd(ctx, 6));
            titleRow.addView(UiKit.badge(ctx, badges[i], badgeColors[i], UiKit.withAlpha(badgeColors[i], 28)));
            col.addView(titleRow);
            col.addView(UiKit.text(ctx, m.summary, 9, p.MUTED, false), UiKit.gapTop(ctx, 2));
            mCard.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            mCard.setOnClickListener(v -> {
                selectedMode[0] = m;
                syncModeCards.run();
            });
            modeCards[i] = mCard;
            modeDots[i] = dot;
            body.addView(mCard, UiKit.gapTop(ctx, 6));
        }
        syncModeCards.run();

        // Section 2: Core authentication panel
        body.addView(UiKit.text(ctx, "组网认证", 12, p.FG, true), UiKit.gapTop(ctx, 14));
        LinearLayout authPanel = UiKit.panel(ctx, p);
        authPanel.addView(UiKit.text(ctx, "EasyTier 网络名", 10, p.MUTED, true));
        EditText etNetName = UiKit.input(ctx, p, "如 bbben.xyz-62444", true);
        etNetName.setText(cfg.networkName);
        authPanel.addView(etNetName, UiKit.gapTop(ctx, 4));

        LinearLayout secHeader = new LinearLayout(ctx);
        secHeader.setOrientation(LinearLayout.HORIZONTAL);
        secHeader.setGravity(Gravity.CENTER_VERTICAL);
        secHeader.addView(UiKit.text(ctx, "EasyTier 网络密钥", 10, p.MUTED, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (hgm.hasSecret()) {
            secHeader.addView(UiKit.badge(ctx, "KeyStore 硬件加密", p.SUCCESS, UiKit.withAlpha(p.SUCCESS, 28)));
        }
        authPanel.addView(secHeader, UiKit.gapTop(ctx, 10));

        LinearLayout secRow = new LinearLayout(ctx);
        secRow.setOrientation(LinearLayout.HORIZONTAL);
        secRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText etSecret = UiKit.input(ctx, p,
                hgm.hasSecret() ? "已加密保存（留空保留原密钥）" : "输入 EasyTier 网络密钥", true);
        etSecret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        secRow.addView(etSecret, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        final boolean[] secretVisible = new boolean[]{false};
        Button eyeBtn = UiKit.button(ctx, p, "显示", UiKit.BtnStyle.GHOST, true);
        eyeBtn.setOnClickListener(v -> {
            secretVisible[0] = !secretVisible[0];
            int selPos = etSecret.getSelectionEnd();
            etSecret.setInputType(secretVisible[0]
                    ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                    : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
            if (selPos >= 0 && selPos <= etSecret.getText().length()) etSecret.setSelection(selPos);
            eyeBtn.setText(secretVisible[0] ? "隐藏" : "显示");
        });
        LinearLayout.LayoutParams eyeLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        eyeLp.setMarginStart(UiKit.dp(ctx, 6));
        secRow.addView(eyeBtn, eyeLp);
        authPanel.addView(secRow, UiKit.gapTop(ctx, 4));
        authPanel.addView(UiKit.mono(ctx, "查看命令: grep network_secret /opt/easytier/config/default.conf", 8, p.MUTED),
                UiKit.gapTop(ctx, 5));
        body.addView(authPanel, UiKit.gapTop(ctx, 6));

        // Section 3: Ecosystem linkage
        body.addView(UiKit.text(ctx, "生态联动", 12, p.FG, true), UiKit.gapTop(ctx, 14));
        LinearLayout linkPanel = UiKit.panel(ctx, p);
        CheckBox cbXiaoA = new CheckBox(ctx);
        cbXiaoA.setText("在外自动让「小 A」走回家代理");
        cbXiaoA.setTextColor(p.FG);
        cbXiaoA.setTextSize(11);
        cbXiaoA.setChecked(cfg.autoProxyXiaoA);
        linkPanel.addView(cbXiaoA);

        CheckBox cbUml = new CheckBox(ctx);
        cbUml.setText("允许一键复制本机 UML 代理命令");
        cbUml.setTextColor(p.FG);
        cbUml.setTextSize(11);
        cbUml.setChecked(cfg.autoProxyUml);
        linkPanel.addView(cbUml, UiKit.gapTop(ctx, 2));
        body.addView(linkPanel, UiKit.gapTop(ctx, 6));

        // Section 4: Collapsible advanced network parameters (default collapsed)
        LinearLayout advToggle = new LinearLayout(ctx);
        advToggle.setOrientation(LinearLayout.HORIZONTAL);
        advToggle.setGravity(Gravity.CENTER_VERTICAL);
        advToggle.setPadding(UiKit.dp(ctx, 12), UiKit.dp(ctx, 9), UiKit.dp(ctx, 12), UiKit.dp(ctx, 9));
        advToggle.setBackground(UiKit.roundBg(p.CARD, UiKit.dp(ctx, 9), p.EDGE, UiKit.dp(ctx, 1)));
        TextView advTitle = UiKit.text(ctx, "高级网络参数 ▸", 11, p.FG, true);
        advToggle.addView(advTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        advToggle.addView(UiKit.text(ctx, "节点 · IP · 端口", 9, p.MUTED, false));

        LinearLayout advPanel = UiKit.panel(ctx, p);
        advPanel.setVisibility(View.GONE);

        advPanel.addView(UiKit.text(ctx, "初始节点 (peers，逗号分隔)", 10, p.MUTED, true));
        EditText etPeers = UiKit.input(ctx, p, "tcp://bbben.xyz:11010,udp://bbben.xyz:11010", true);
        etPeers.setText(cfg.peers);
        advPanel.addView(etPeers, UiKit.gapTop(ctx, 4));

        advPanel.addView(UiKit.text(ctx, "平板虚拟 IPv4", 10, p.MUTED, true), UiKit.gapTop(ctx, 8));
        EditText etVip = UiKit.input(ctx, p, "如 10.144.144.14/24", true);
        etVip.setText(cfg.localVirtualIp);
        advPanel.addView(etVip, UiKit.gapTop(ctx, 4));

        LinearLayout gwRow = new LinearLayout(ctx);
        gwRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout lanCol = new LinearLayout(ctx);
        lanCol.setOrientation(LinearLayout.VERTICAL);
        lanCol.addView(UiKit.text(ctx, "Mint 局域网 IP", 10, p.MUTED, true));
        EditText etLanGw = UiKit.input(ctx, p, "192.168.31.60", true);
        etLanGw.setText(cfg.gatewayLanIp);
        lanCol.addView(etLanGw, UiKit.gapTop(ctx, 4));
        gwRow.addView(lanCol, tileLp(ctx, true));

        LinearLayout etCol = new LinearLayout(ctx);
        etCol.setOrientation(LinearLayout.VERTICAL);
        etCol.addView(UiKit.text(ctx, "Mint EasyTier IP", 10, p.MUTED, true));
        EditText etEtGw = UiKit.input(ctx, p, "10.144.144.13", true);
        etEtGw.setText(cfg.gatewayEtIp);
        etCol.addView(etEtGw, UiKit.gapTop(ctx, 4));
        gwRow.addView(etCol, tileLp(ctx, false));
        advPanel.addView(gwRow, UiKit.gapTop(ctx, 8));

        advPanel.addView(UiKit.text(ctx, "端口（Mihomo / PAC / 本地 SOCKS5）", 10, p.MUTED, true), UiKit.gapTop(ctx, 8));
        LinearLayout pRow = new LinearLayout(ctx);
        pRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText etMihomo = UiKit.input(ctx, p, "Mihomo", true);
        etMihomo.setInputType(InputType.TYPE_CLASS_NUMBER);
        etMihomo.setText(String.valueOf(cfg.mihomoPort));
        EditText etPac = UiKit.input(ctx, p, "PAC", true);
        etPac.setInputType(InputType.TYPE_CLASS_NUMBER);
        etPac.setText(String.valueOf(cfg.pacPort));
        EditText etSocks = UiKit.input(ctx, p, "SOCKS5", true);
        etSocks.setInputType(InputType.TYPE_CLASS_NUMBER);
        etSocks.setText(String.valueOf(cfg.localSocksPort));
        pRow.addView(etMihomo, tileLp(ctx, true));
        pRow.addView(etPac, tileLp(ctx, true));
        pRow.addView(etSocks, tileLp(ctx, false));
        advPanel.addView(pRow, UiKit.gapTop(ctx, 4));

        Button resetBtn = UiKit.button(ctx, p, "恢复推荐默认参数", UiKit.BtnStyle.GHOST, true);
        resetBtn.setOnClickListener(v -> {
            etNetName.setText(defs.networkName);
            etPeers.setText(defs.peers);
            etVip.setText(defs.localVirtualIp);
            etLanGw.setText(defs.gatewayLanIp);
            etEtGw.setText(defs.gatewayEtIp);
            etMihomo.setText(String.valueOf(defs.mihomoPort));
            etPac.setText(String.valueOf(defs.pacPort));
            etSocks.setText(String.valueOf(defs.localSocksPort));
            Toast.makeText(ctx, "已填入默认参数（不影响已保存密钥）", Toast.LENGTH_SHORT).show();
        });
        advPanel.addView(resetBtn, UiKit.gapTop(ctx, 8));

        final boolean[] advOpen = new boolean[]{false};
        advToggle.setOnClickListener(v -> {
            advOpen[0] = !advOpen[0];
            advPanel.setVisibility(advOpen[0] ? View.VISIBLE : View.GONE);
            advTitle.setText(advOpen[0] ? "高级网络参数 ▾" : "高级网络参数 ▸");
        });

        body.addView(advToggle, UiKit.gapTop(ctx, 14));
        body.addView(advPanel, UiKit.gapTop(ctx, 6));

        sv.addView(body);
        AlertDialog dlg = new AlertDialog.Builder(ctx)
                .setTitle("回家网关配置")
                .setView(sv)
                .setPositiveButton("保存配置", null)
                .setNegativeButton("取消", null)
                .create();
        dlg.setOnShowListener(di -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String vip = etVip.getText().toString().trim();
            String etGw = etEtGw.getText().toString().trim();
            Runnable commitSave = () -> {
                try {
                    HomeGatewayStore.Config next = new HomeGatewayStore.Config(
                            selectedMode[0],
                            etNetName.getText().toString(),
                            etPeers.getText().toString(),
                            vip,
                            cfg.hostname,
                            etLanGw.getText().toString(),
                            etGw,
                            parsePort(etMihomo.getText().toString(), 7897),
                            parsePort(etPac.getText().toString(), 8080),
                            parsePort(etSocks.getText().toString(), 10808),
                            cfg.enableExitNode,
                            cfg.relayNodeId,
                            cbXiaoA.isChecked(),
                            cbUml.isChecked());
                    boolean wasRunning = hgm.isRunning();
                    hgm.saveConfig(next);
                    String newSec = etSecret.getText().toString().trim();
                    if (!newSec.isEmpty()) hgm.saveSecret(newSec);
                    dlg.dismiss();
                    if (wasRunning) {
                        Toast.makeText(ctx, "配置已保存，正在自动重启回家网关…", Toast.LENGTH_SHORT).show();
                        Activity act = ctx instanceof Activity ? (Activity) ctx : null;
                        hgm.restartWithActivity(act, () -> {
                            Runnable notify = () -> {
                                String msg = hgm.isRunning()
                                        ? ("回家网关已重启 (" + next.mode.label + ")")
                                        : ("重启失败: " + hgm.lastError());
                                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
                                if (onSaved != null) onSaved.run();
                            };
                            if (act != null && !act.isFinishing()) act.runOnUiThread(notify);
                            else notify.run();
                        });
                    } else {
                        Toast.makeText(ctx, "回家网关配置已保存", Toast.LENGTH_SHORT).show();
                        if (onSaved != null) onSaved.run();
                    }
                } catch (Exception e) {
                    Toast.makeText(ctx, "保存失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            };
            if (selectedMode[0] != HomeGatewayStore.Mode.SSH_TUNNEL
                    && !HomeGatewayStore.isSameIpv4Slash24(vip, etGw)) {
                new AlertDialog.Builder(ctx)
                        .setTitle("网段不一致警告")
                        .setMessage("平板虚拟 IP (" + vip + ") 与 Mint EasyTier IP (" + etGw
                                + ") 不在同一 /24 网段，回包路由将失败。建议改为同一网段（如 10.144.144.x/24）。")
                        .setPositiveButton("仍要保存", (d2, w2) -> commitSave.run())
                        .setNegativeButton("返回修改", null)
                        .show();
            } else {
                commitSave.run();
            }
        }));
        dlg.show();
    }

    private static String formatBytes(long b) {
        if (b < 1024L) return b + "B";
        if (b < 1024L * 1024L) return String.format(Locale.US, "%.1fKB", b / 1024.0);
        if (b < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1fMB", b / (1024.0 * 1024.0));
        return String.format(Locale.US, "%.2fGB", b / (1024.0 * 1024.0 * 1024.0));
    }

    private static int parsePort(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private static void copy(Context ctx, String label, String text) {
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, text));
    }
}

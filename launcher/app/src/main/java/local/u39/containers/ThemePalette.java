package local.u39.containers;

import android.content.res.Configuration;

/**
 * v7.0 macOS-grade Linux Cloud Ops Design Tokens.
 * Deep Space Graphite dark mode (default) + macOS Cool Gray light mode.
 */
final class ThemePalette {
    final boolean dark;
    final int BG, SIDEBAR_BG, CARD, CARD_ELEVATED, STATUS_BAR_BG, TERM, EDGE, FG, MUTED;
    final int ACCENT, SUCCESS, INFO, WARN, ERROR;
    final int terminalText = 0xfff2f5f7, terminalHint = 0xffb7c2cc;
    final int onAccent, ripple, dialogTheme, widgetTheme;

    ThemePalette(String mode, Configuration config) {
        this("dark".equals(mode) || (!"light".equals(mode)
                && config != null
                && (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES));
    }

    /** Pure-Java constructor for unit tests and deterministic palette checks. */
    ThemePalette(boolean dark) {
        this.dark = dark;
        BG = dark ? 0xff0d1117 : 0xfff2f4f8;
        SIDEBAR_BG = dark ? 0xff11161e : 0xffebf0f5;
        CARD = dark ? 0xff161b22 : 0xffffffff;
        CARD_ELEVATED = dark ? 0xff1c2128 : 0xfff8fafc;
        STATUS_BAR_BG = dark ? 0xff0b0f14 : 0xffe4eaf1;
        TERM = 0xff0d1117;
        EDGE = dark ? 0xff30363d : 0xffdce3ec;
        FG = dark ? 0xffe6edf3 : 0xff1b2733;
        MUTED = dark ? 0xff8b949e : 0xff64748b;
        ACCENT = dark ? 0xff0a84ff : 0xff007aff;
        SUCCESS = dark ? 0xff30d158 : 0xff16a34a;
        INFO = dark ? 0xff64d2ff : 0xff0284c7;
        WARN = dark ? 0xffff9f0a : 0xffd97706;
        ERROR = dark ? 0xffff453a : 0xffdc2626;
        onAccent = 0xffffffff;
        ripple = (ACCENT & 0x00ffffff) | 0x2e000000;
        widgetTheme = dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar;
        dialogTheme = dark ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert;
    }
}

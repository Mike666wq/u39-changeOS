package local.u39.containers;

import android.content.res.Configuration;

final class ThemePalette {
    final boolean dark;
    final int BG, CARD, TERM, EDGE, FG, MUTED, ACCENT, INFO, WARN, ERROR;
    final int terminalText = 0xfff2f5f7, terminalHint = 0xffb7c2cc;
    final int onAccent, ripple, dialogTheme, widgetTheme;

    ThemePalette(String mode, Configuration config) {
        dark = "dark".equals(mode) || (!"light".equals(mode)
                && (config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES);
        BG = dark ? 0xff0d1117 : 0xfff4f7fa;
        CARD = dark ? 0xff161b22 : 0xffffffff;
        TERM = 0xff101820;
        EDGE = dark ? 0xff30363d : 0xffd7e0e8;
        FG = dark ? 0xffe6edf3 : 0xff1b2733;
        MUTED = dark ? 0xff9daab8 : 0xff617181;
        ACCENT = dark ? 0xff58e6b3 : 0xff087f5b;
        INFO = dark ? 0xff79b8ff : 0xff1769aa;
        WARN = dark ? 0xffe9b949 : 0xffa15c00;
        ERROR = dark ? 0xffff7b72 : 0xffb42318;
        onAccent = dark ? BG : CARD;
        ripple = (INFO & 0x00ffffff) | 0x33000000;
        widgetTheme = dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar;
        dialogTheme = dark ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert;
    }
}

package com.worminal.app.util;

import android.app.Application;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.util.TypedValue;

import com.google.android.material.color.DynamicColors;
import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TextStyle;

/** Material You dynamic colors + terminal palette generation. */
public final class ThemeManager {

    private ThemeManager() {}

    // Dark-oriented ANSI palette (readable on dark Material surfaces).
    private static final int[] ANSI_DARK = {
        0xff5c6370, 0xffff6b81, 0xff7ee787, 0xffe3b341, 0xff79c0ff, 0xffd2a8ff, 0xff56d4dd, 0xffc9d1d9,
        0xff8b949e, 0xffff7b8a, 0xff9be9a8, 0xfff2cc60, 0xffa5d6ff, 0xffe2c5ff, 0xff76e3ea, 0xffffffff
    };

    // Light-oriented ANSI palette (readable on light Material surfaces).
    private static final int[] ANSI_LIGHT = {
        0xff42474e, 0xffb3261e, 0xff1b6e20, 0xff8a5a00, 0xff0b57d0, 0xff7d3c98, 0xff006874, 0xff8e9199,
        0xff72777f, 0xffc5221f, 0xff2e7d32, 0xffa06b00, 0xff1a73e8, 0xff8e44ad, 0xff00838f, 0xff202124
    };

    public static void applyDynamicColors(Application application) {
        try {
            DynamicColors.applyToActivitiesIfAvailable(application);
        } catch (Throwable ignored) {
        }
    }

    public static boolean isNight(Context context) {
        int mode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    public static int resolveColor(Context context, int attr, int fallback) {
        try {
            TypedValue tv = new TypedValue();
            if (context.getTheme().resolveAttribute(attr, tv, true)) {
                if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                    return tv.data;
                }
                if (tv.resourceId != 0) {
                    return context.getResources().getColor(tv.resourceId, context.getTheme());
                }
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    public static int colorPrimary(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorPrimary, 0xff0f766e);
    }

    public static int colorOnPrimary(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorOnPrimary, Color.WHITE);
    }

    public static int colorPrimaryContainer(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorPrimaryContainer, 0xffccfbf1);
    }

    public static int colorOnPrimaryContainer(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorOnPrimaryContainer, 0xff042f2e);
    }

    public static int colorSecondaryContainer(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorSecondaryContainer, 0xffe0f2f1);
    }

    public static int colorOnSecondaryContainer(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorOnSecondaryContainer, 0xff00201f);
    }

    public static int colorSurface(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorSurface, isNight(c) ? 0xff121212 : 0xfffafafa);
    }

    public static int colorOnSurface(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorOnSurface, isNight(c) ? 0xffe6e1e5 : 0xff1c1b1f);
    }

    public static int colorOnSurfaceVariant(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorOnSurfaceVariant, isNight(c) ? 0xffcac4d0 : 0xff49454f);
    }

    public static int colorSurfaceContainer(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorSurfaceContainer,
            isNight(c) ? 0xff211f26 : 0xfff3edf7);
    }

    public static int colorSurfaceContainerLow(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorSurfaceContainerLow,
            isNight(c) ? 0xff1d1b20 : 0xfff7f2fa);
    }

    public static int colorSurfaceContainerHigh(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorSurfaceContainerHigh,
            isNight(c) ? 0xff2b2930 : 0xffece6f0);
    }

    public static int colorSurfaceContainerHighest(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorSurfaceContainerHighest,
            isNight(c) ? 0xff36343b : 0xffe6e0e9);
    }

    public static int colorOutlineVariant(Context c) {
        return resolveColor(c, com.google.android.material.R.attr.colorOutlineVariant, isNight(c) ? 0xff49454f : 0xffcac4d0);
    }

    /** Signature of the current terminal palette inputs; changes trigger a palette refresh. */
    public static String paletteSignature(Context context) {
        Prefs prefs = new Prefs(context);
        boolean night = isNight(context);
        StringBuilder sb = new StringBuilder();
        sb.append(night).append('|').append(prefs.getPalette()).append('|').append(prefs.isAmoled());
        if (Prefs.PALETTE_MATERIAL.equals(prefs.getPalette())) {
            sb.append('|').append(colorSurface(context)).append('|').append(colorOnSurface(context))
                .append('|').append(colorPrimary(context));
        }
        return sb.toString();
    }

    /**
     * Builds the current terminal palette from Material You (dynamic) colors or the classic scheme
     * and installs it into Termux's global TerminalColors scheme. Must be called before creating a
     * session, and again before resetting existing sessions after a theme change.
     */
    public static void installTerminalPalette(Context context) {
        Prefs prefs = new Prefs(context);
        boolean night = isNight(context);
        boolean material = !Prefs.PALETTE_CLASSIC.equals(prefs.getPalette());
        boolean amoled = prefs.isAmoled() && night;

        int background;
        int foreground;
        int cursor;
        if (material) {
            background = colorSurface(context);
            foreground = colorOnSurface(context);
            cursor = colorPrimary(context);
        } else {
            background = night ? 0xff101418 : 0xfffafafa;
            foreground = night ? 0xffe6edf3 : 0xff1f2328;
            cursor = night ? 0xff3ddc97 : 0xff0f766e;
        }
        if (amoled) background = 0xff000000;
        foreground = ensureContrast(foreground, background, 4.5f);

        int[] scheme = TerminalColors.COLOR_SCHEME.mDefaultColors;
        int[] ansi = night ? ANSI_DARK : ANSI_LIGHT;
        System.arraycopy(ansi, 0, scheme, 0, ansi.length);
        // Keep the 216-color cube from Termux defaults; only make sure the first entries
        // and special colors follow the active theme. ANSI 0/8 come straight from the
        // theme-aware palette above so black stays readable on light backgrounds.
        scheme[TextStyle.COLOR_INDEX_FOREGROUND] = foreground;
        scheme[TextStyle.COLOR_INDEX_BACKGROUND] = background;
        scheme[TextStyle.COLOR_INDEX_CURSOR] = cursor == background ? foreground : cursor;
    }

    public static void resetSessionColors(TerminalSession session) {
        if (session == null) return;
        TerminalEmulator emulator = session.getEmulator();
        if (emulator == null) return;
        try {
            emulator.mColors.reset();
        } catch (Throwable ignored) {
        }
    }

    private static int ensureContrast(int fg, int bg, float minRatio) {
        if (contrastRatio(fg, bg) >= minRatio) return fg;
        int white = 0xffffffff;
        int black = 0xff000000;
        return contrastRatio(white, bg) >= contrastRatio(black, bg) ? white : black;
    }

    private static double luminance(int color) {
        double[] c = {Color.red(color) / 255.0, Color.green(color) / 255.0, Color.blue(color) / 255.0};
        for (int i = 0; i < 3; i++) {
            c[i] = c[i] <= 0.03928 ? c[i] / 12.92 : Math.pow((c[i] + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
    }

    private static double contrastRatio(int a, int b) {
        double la = luminance(a);
        double lb = luminance(b);
        double lighter = Math.max(la, lb);
        double darker = Math.min(la, lb);
        return (lighter + 0.05) / (darker + 0.05);
    }
}

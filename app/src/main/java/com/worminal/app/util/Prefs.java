package com.worminal.app.util;

import android.content.Context;
import android.content.SharedPreferences;

/** App preferences. */
public final class Prefs {

    private static final String FILE = "worminal_prefs";

    public static final String THEME_SYSTEM = "system";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";

    public static final String PALETTE_MATERIAL = "material";
    public static final String PALETTE_CLASSIC = "classic";

    private final SharedPreferences sp;

    public Prefs(Context context) {
        this.sp = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static Prefs get(Context context) {
        return new Prefs(context);
    }

    public int getFontSize() {
        int value = sp.getInt("font_size", 14);
        if (value < 8) value = 8;
        if (value > 30) value = 30;
        return value;
    }

    public void setFontSize(int value) {
        if (value < 8) value = 8;
        if (value > 30) value = 30;
        sp.edit().putInt("font_size", value).apply();
    }

    public String getThemeMode() {
        return sp.getString("theme_mode", THEME_SYSTEM);
    }

    public void setThemeMode(String mode) {
        sp.edit().putString("theme_mode", mode).apply();
    }

    public String getPalette() {
        return sp.getString("palette", PALETTE_MATERIAL);
    }

    public void setPalette(String palette) {
        sp.edit().putString("palette", palette).apply();
    }

    public boolean isAmoled() {
        return sp.getBoolean("amoled", false);
    }

    public void setAmoled(boolean value) {
        sp.edit().putBoolean("amoled", value).apply();
    }

    public boolean isBlinkCursor() {
        return sp.getBoolean("blink_cursor", true);
    }

    public void setBlinkCursor(boolean value) {
        sp.edit().putBoolean("blink_cursor", value).apply();
    }

    public boolean isKeepScreenOn() {
        return sp.getBoolean("keep_screen_on", true);
    }

    public void setKeepScreenOn(boolean value) {
        sp.edit().putBoolean("keep_screen_on", value).apply();
    }

    public boolean isExtraKeysVisible() {
        return sp.getBoolean("extra_keys_visible", true);
    }

    public void setExtraKeysVisible(boolean value) {
        sp.edit().putBoolean("extra_keys_visible", value).apply();
    }

    public boolean isNetworkTurbo() {
        return sp.getBoolean("network_turbo", true);
    }

    public void setNetworkTurbo(boolean value) {
        sp.edit().putBoolean("network_turbo", value).apply();
    }

    public String getActiveDistro() {
        return sp.getString("active_distro", "debian");
    }

    public void setActiveDistro(String id) {
        if (id == null) sp.edit().remove("active_distro").apply();
        else sp.edit().putString("active_distro", id).apply();
    }

    public String getInstalledJson() {
        return sp.getString("installed_distros", "[]");
    }

    public void setInstalledJson(String json) {
        sp.edit().putString("installed_distros", json).apply();
    }

    public SharedPreferences raw() {
        return sp;
    }
}

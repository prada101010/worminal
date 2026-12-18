package com.worminal.app;

import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.appcompat.app.AppCompatDelegate;

import com.worminal.app.runtime.ProotRuntime;
import com.worminal.app.terminal.SessionManager;
import com.worminal.app.util.Prefs;
import com.worminal.app.util.ThemeManager;
import com.worminal.app.util.WorminalDirs;

public class WorminalApp extends Application {

    public static final String NOTIF_CHANNEL_ID = "worminal_session";

    @Override
    public void onCreate() {
        super.onCreate();
        Prefs prefs = new Prefs(this);
        applyThemeMode(prefs.getThemeMode());
        ThemeManager.applyDynamicColors(this);
        WorminalDirs.ensureBaseDirs(this);
        createNotificationChannel(this);
        SessionManager.init(this);
        // Warm up proot bootstrap off the main thread so the first session starts quickly.
        new Thread(() -> {
            try {
                ProotRuntime.ensureBootstrap(getApplicationContext());
            } catch (Throwable ignored) {
            }
        }, "worminal-bootstrap").start();
    }

    public static void applyThemeMode(String mode) {
        int nightMode;
        if (Prefs.THEME_LIGHT.equals(mode)) {
            nightMode = AppCompatDelegate.MODE_NIGHT_NO;
        } else if (Prefs.THEME_DARK.equals(mode)) {
            nightMode = AppCompatDelegate.MODE_NIGHT_YES;
        } else {
            nightMode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        }
        AppCompatDelegate.setDefaultNightMode(nightMode);
    }

    public static void createNotificationChannel(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm == null) return;
            NotificationChannel channel = new NotificationChannel(
                NOTIF_CHANNEL_ID,
                context.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(context.getString(R.string.notif_channel_desc));
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
        }
    }

    public static String versionName(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "1.0.0";
        }
    }
}

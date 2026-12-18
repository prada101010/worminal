package com.worminal.app.service;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import com.worminal.app.R;
import com.worminal.app.WorminalApp;
import com.worminal.app.distro.InstallManager;
import com.worminal.app.terminal.SessionManager;
import com.worminal.app.ui.MainActivity;
import com.worminal.app.util.Prefs;

/** Foreground service that keeps sessions alive and applies network turbo locks/binding. */
public class WorminalService extends Service {

    public static final int NOTIFICATION_ID = 101;
    private static final String ACTION_REFRESH = "com.worminal.app.action.REFRESH";

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private boolean turboActive = false;

    public static void ensureRunning(Context context) {
        try {
            Intent intent = new Intent(context, WorminalService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void refresh(Context context) {
        try {
            if (SessionManager.getInstance().getSessionCount() <= 0 && !InstallManager.get(context).isRunning()) {
                return;
            }
            Intent intent = new Intent(context, WorminalService.class);
            intent.setAction(ACTION_REFRESH);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void sessionsChanged(Context context) {
        if (SessionManager.getInstance().getSessionCount() > 0) {
            ensureRunning(context);
        } else if (!InstallManager.get(context).isRunning()) {
            stop(context);
        } else {
            refresh(context);
        }
    }

    public static void stop(Context context) {
        try {
            context.stopService(new Intent(context, WorminalService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        WorminalApp.createNotificationChannel(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIFICATION_ID, buildNotification());
        boolean hasSessions = SessionManager.getInstance().getSessionCount() > 0;
        boolean installing = InstallManager.get(this).isRunning();
        if (!hasSessions && !installing) {
            stopSelf();
            return START_NOT_STICKY;
        }
        applyNetworkTurbo(Prefs.get(this).isNetworkTurbo());
        return START_NOT_STICKY;
    }

    private Notification buildNotification() {
        Prefs prefs = Prefs.get(this);
        boolean turbo = prefs.isNetworkTurbo();
        boolean installing = InstallManager.get(this).isRunning();
        String text;
        if (installing) {
            text = getString(turbo ? R.string.notif_text_install_turbo : R.string.notif_text_install);
        } else {
            text = getString(turbo ? R.string.notif_text_turbo : R.string.notif_text_normal);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) piFlags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, open, piFlags);

        return new NotificationCompat.Builder(this, WorminalApp.NOTIF_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_terminal_logo)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setShowWhen(false)
            .build();
    }

    @SuppressWarnings("deprecation")
    private void applyNetworkTurbo(boolean enabled) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification());
        } catch (Throwable ignored) {
        }

        if (enabled) {
            try {
                if (wakeLock == null) {
                    PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "worminal:turbo");
                        wakeLock.setReferenceCounted(false);
                    }
                }
                if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire();
            } catch (Throwable ignored) {
            }
            try {
                if (wifiLock == null) {
                    WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    if (wm != null) {
                        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "worminal:turbo");
                        wifiLock.setReferenceCounted(false);
                    }
                }
                if (wifiLock != null && !wifiLock.isHeld()) wifiLock.acquire();
            } catch (Throwable ignored) {
            }
            bindToActiveNetwork();
        } else {
            releaseLocks();
        }
        turboActive = enabled;
    }

    private void bindToActiveNetwork() {
        try {
            if (connectivityManager == null) {
                connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            }
            if (connectivityManager == null) return;
            if (networkCallback == null) {
                networkCallback = new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(Network network) {
                        if (turboActive) {
                            try {
                                connectivityManager.bindProcessToNetwork(network);
                            } catch (Throwable ignored) {
                            }
                        }
                    }

                    @Override
                    public void onLost(Network network) {
                        if (!turboActive) return;
                        try {
                            Network active = connectivityManager.getActiveNetwork();
                            if (active != null) connectivityManager.bindProcessToNetwork(active);
                        } catch (Throwable ignored) {
                        }
                    }
                };
                connectivityManager.registerDefaultNetworkCallback(networkCallback);
            }
            Network active = connectivityManager.getActiveNetwork();
            if (active != null) connectivityManager.bindProcessToNetwork(active);
        } catch (Throwable ignored) {
        }
    }

    private void releaseLocks() {
        try {
            if (connectivityManager != null) {
                if (networkCallback != null) {
                    connectivityManager.unregisterNetworkCallback(networkCallback);
                    networkCallback = null;
                }
                connectivityManager.bindProcessToNetwork(null);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        } catch (Throwable ignored) {
        }
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        releaseLocks();
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

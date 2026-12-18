package com.worminal.app.terminal;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import android.widget.Toast;

import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.worminal.app.R;
import com.worminal.app.distro.DistroManager;
import com.worminal.app.runtime.ProotRuntime;
import com.worminal.app.service.WorminalService;
import com.worminal.app.util.ThemeManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Owns terminal sessions independently of Activity lifecycle so sessions keep running while
 * screens are recreated or while Worminal is in the background.
 */
public final class SessionManager {

    public static final class WormSession {
        public final TerminalSession session;
        public final String distroId;
        public final String distroName;
        public String name;
        public boolean exited;

        WormSession(TerminalSession session, String distroId, String distroName, String name) {
            this.session = session;
            this.distroId = distroId;
            this.distroName = distroName;
            this.name = name;
        }
    }

    public interface Listener {
        void onSessionsChanged();
        void onCurrentSessionChanged();
        void onSessionTextChanged(TerminalSession session);
        void onSessionFinished(TerminalSession session);
        void onSessionColorsChanged(TerminalSession session);
        void onCursorStateChanged(boolean enabled);
    }

    private static SessionManager instance;

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<WormSession> sessions = new ArrayList<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private WormSession current;
    private final TerminalSessionClient client = new Client();

    private SessionManager(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public static synchronized void init(Context context) {
        if (instance == null) instance = new SessionManager(context);
    }

    public static SessionManager getInstance() {
        SessionManager sm = instance;
        if (sm == null) throw new IllegalStateException("SessionManager not initialized");
        return sm;
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public synchronized int getSessionCount() {
        return sessions.size();
    }

    public synchronized List<WormSession> getSessions() {
        return new ArrayList<>(sessions);
    }

    public synchronized WormSession getCurrent() {
        return current;
    }

    public synchronized WormSession find(TerminalSession session) {
        if (session == null) return null;
        for (WormSession ws : sessions) {
            if (ws.session == session) return ws;
        }
        return null;
    }

    public synchronized WormSession findRunningForDistro(String distroId) {
        if (distroId == null) return null;
        for (int i = sessions.size() - 1; i >= 0; i--) {
            WormSession ws = sessions.get(i);
            if (distroId.equals(ws.distroId) && !ws.exited && ws.session.isRunning()) return ws;
        }
        return null;
    }

    public synchronized boolean isDistroRunning(String distroId) {
        if (distroId == null) return false;
        for (WormSession ws : sessions) {
            if (distroId.equals(ws.distroId) && !ws.exited && ws.session.isRunning()) return true;
        }
        return false;
    }

    public synchronized WormSession createSession(DistroManager.Distro distro, ProotRuntime.SessionSpec spec) {
        ThemeManager.installTerminalPalette(appContext);
        String base = distro.name == null || distro.name.isEmpty() ? distro.id : distro.name;
        Set<String> used = new HashSet<>();
        for (WormSession ws : sessions) used.add(ws.name);
        String name;
        if (!used.contains(base)) {
            name = base;
        } else {
            int n = 2;
            while (used.contains(appContext.getString(R.string.session_numbered_name, base, n))) n++;
            name = appContext.getString(R.string.session_numbered_name, base, n);
        }
        TerminalSession ts = new TerminalSession(spec.shellPath, spec.cwd, spec.args, spec.env,
            TerminalEmulator.DEFAULT_TERMINAL_TRANSCRIPT_ROWS, client);
        ts.mSessionName = name;
        WormSession ws = new WormSession(ts, distro.id, distro.name, name);
        sessions.add(ws);
        current = ws;
        notifySessionsChanged();
        notifyCurrentChanged();
        WorminalService.sessionsChanged(appContext);
        return ws;
    }

    public void closeSession(TerminalSession session) {
        final WormSession removed;
        final boolean wasCurrent;
        synchronized (this) {
            int index = -1;
            for (int i = 0; i < sessions.size(); i++) {
                if (sessions.get(i).session == session) {
                    index = i;
                    break;
                }
            }
            if (index < 0) return;
            removed = sessions.remove(index);
            removed.exited = true;
            wasCurrent = current == removed;
            if (wasCurrent) {
                if (sessions.isEmpty()) {
                    current = null;
                } else {
                    int nextIndex = Math.min(index, sessions.size() - 1);
                    current = sessions.get(nextIndex);
                }
            }
        }
        try {
            removed.session.finishIfRunning();
        } catch (Throwable ignored) {
        }
        notifySessionsChanged();
        if (wasCurrent) notifyCurrentChanged();
        WorminalService.sessionsChanged(appContext);
    }

    public void setCurrent(TerminalSession session) {
        boolean changed;
        synchronized (this) {
            WormSession target = find(session);
            if (target == null) return;
            changed = current != target;
            current = target;
        }
        if (changed) {
            notifySessionsChanged();
            notifyCurrentChanged();
        }
    }

    public void renameSession(TerminalSession session, String newName) {
        if (newName == null) return;
        String trimmed = newName.trim();
        if (trimmed.isEmpty()) return;
        synchronized (this) {
            WormSession ws = find(session);
            if (ws == null) return;
            ws.name = trimmed;
            ws.session.mSessionName = trimmed;
        }
        notifySessionsChanged();
    }

    /** Re-applies the terminal palette (after a theme/palette/AMOLED change) to live sessions. */
    public void refreshTerminalColors(final Context themeContext) {
        runOnMain(() -> {
            ThemeManager.installTerminalPalette(themeContext);
            for (WormSession ws : getSessions()) {
                ThemeManager.resetSessionColors(ws.session);
            }
        });
    }

    public void pasteFromClipboard(TerminalSession target) {
        try {
            ClipboardManager cm = (ClipboardManager) appContext.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm != null ? cm.getPrimaryClip() : null;
            if (clip == null || clip.getItemCount() == 0) {
                Toast.makeText(appContext, R.string.clipboard_empty, Toast.LENGTH_SHORT).show();
                return;
            }
            CharSequence text = clip.getItemAt(0).coerceToText(appContext);
            if (text == null || text.length() == 0) {
                Toast.makeText(appContext, R.string.clipboard_empty, Toast.LENGTH_SHORT).show();
                return;
            }
            TerminalSession session = target;
            if (session == null) {
                WormSession cur = getCurrent();
                session = cur == null ? null : cur.session;
            }
            if (session != null && session.getEmulator() != null) {
                session.getEmulator().paste(text.toString());
            }
        } catch (Throwable t) {
            Toast.makeText(appContext, R.string.clipboard_empty, Toast.LENGTH_SHORT).show();
        }
    }

    private void runOnMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else mainHandler.post(r);
    }

    private void notifySessionsChanged() {
        runOnMain(() -> {
            for (Listener l : listeners) {
                try {
                    l.onSessionsChanged();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private void notifyCurrentChanged() {
        runOnMain(() -> {
            for (Listener l : listeners) {
                try {
                    l.onCurrentSessionChanged();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private final class Client implements TerminalSessionClient {

        @Override
        public void onTextChanged(TerminalSession changedSession) {
            for (Listener l : listeners) {
                try {
                    l.onSessionTextChanged(changedSession);
                } catch (Throwable ignored) {
                }
            }
        }

        @Override
        public void onTitleChanged(TerminalSession changedSession) {
            // Session display names are fixed to distro names / user renames, so title escapes are ignored.
        }

        @Override
        public void onSessionFinished(TerminalSession finishedSession) {
            synchronized (SessionManager.this) {
                WormSession ws = find(finishedSession);
                if (ws == null) return;
                ws.exited = true;
            }
            runOnMain(() -> {
                for (Listener l : listeners) {
                    try {
                        l.onSessionFinished(finishedSession);
                    } catch (Throwable ignored) {
                    }
                }
                // Always clean up finished sessions, even if no Activity is listening.
                closeSession(finishedSession);
            });
        }

        @Override
        public void onCopyTextToClipboard(TerminalSession session, String text) {
            if (text == null) return;
            runOnMain(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) appContext.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Worminal", text));
                    Toast.makeText(appContext, R.string.copied, Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {
                }
            });
        }

        @Override
        public void onPasteTextFromClipboard(TerminalSession session) {
            runOnMain(() -> pasteFromClipboard(session));
        }

        @Override
        public void onBell(TerminalSession session) {
            runOnMain(() -> {
                try {
                    Vibrator v = (Vibrator) appContext.getSystemService(Context.VIBRATOR_SERVICE);
                    if (v != null && v.hasVibrator()) {
                        v.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE));
                    }
                } catch (Throwable ignored) {
                }
            });
        }

        @Override
        public void onColorsChanged(TerminalSession session) {
            runOnMain(() -> {
                for (Listener l : listeners) {
                    try {
                        l.onSessionColorsChanged(session);
                    } catch (Throwable ignored) {
                    }
                }
            });
        }

        @Override
        public void onTerminalCursorStateChange(boolean state) {
            runOnMain(() -> {
                for (Listener l : listeners) {
                    try {
                        l.onCursorStateChanged(state);
                    } catch (Throwable ignored) {
                    }
                }
            });
        }

        @Override
        public Integer getTerminalCursorStyle() {
            return TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
        }

        @Override
        public void logError(String tag, String message) {
            Log.e(tag, message == null ? "" : message);
        }

        @Override
        public void logWarn(String tag, String message) {
            Log.w(tag, message == null ? "" : message);
        }

        @Override
        public void logInfo(String tag, String message) {
            Log.i(tag, message == null ? "" : message);
        }

        @Override
        public void logDebug(String tag, String message) {
            Log.d(tag, message == null ? "" : message);
        }

        @Override
        public void logVerbose(String tag, String message) {
            Log.v(tag, message == null ? "" : message);
        }

        @Override
        public void logStackTraceWithMessage(String tag, String message, Exception e) {
            Log.e(tag, message == null ? "" : message, e);
        }

        @Override
        public void logStackTrace(String tag, Exception e) {
            Log.e(tag, "stack trace", e);
        }
    }
}

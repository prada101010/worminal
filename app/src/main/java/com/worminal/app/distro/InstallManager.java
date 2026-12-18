package com.worminal.app.distro;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import com.worminal.app.R;
import com.worminal.app.net.ParallelDownloader;
import com.worminal.app.service.WorminalService;
import com.worminal.app.util.FileUtilsX;
import com.worminal.app.util.Prefs;
import com.worminal.app.util.WorminalDirs;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Process-wide installation coordinator. Runs a single installation at a time in the background
 * and lets the UI re-attach to progress after configuration changes or navigation.
 */
public final class InstallManager {

    public interface Listener {
        void onInstallStateChanged(State state);
        void onInstallFinished(DistroManager.Distro distro, boolean cancelled, String errorMessage);
    }

    public static final class State {
        public boolean running;
        public String title;
        public String distroName;
        public String status;
        public String detail;
        public boolean indeterminate;
        public int permille;
        public boolean cancelling;
    }

    private static InstallManager instance;

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor;
    private final AtomicBoolean cancelFlag = new AtomicBoolean(false);
    private final Object lock = new Object();
    private volatile State state = new State();
    private volatile Listener listener;

    private InstallManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "worminal-install");
            t.setDaemon(false);
            return t;
        });
    }

    public static synchronized InstallManager get(Context context) {
        if (instance == null) instance = new InstallManager(context);
        return instance;
    }

    public boolean isRunning() {
        return state.running;
    }

    public State getState() {
        State s = state;
        State copy = new State();
        copy.running = s.running;
        copy.title = s.title;
        copy.distroName = s.distroName;
        copy.status = s.status;
        copy.detail = s.detail;
        copy.indeterminate = s.indeterminate;
        copy.permille = s.permille;
        copy.cancelling = s.cancelling;
        return copy;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void clearListener(Listener l) {
        if (listener == l) listener = null;
    }

    public void cancel() {
        if (!state.running) return;
        cancelFlag.set(true);
        State s = copyState();
        s.cancelling = true;
        s.status = appContext.getString(R.string.progress_cancelling);
        s.indeterminate = true;
        state = s;
        mainHandler.post(() -> {
            Listener l = listener;
            if (l != null) l.onInstallStateChanged(getState());
        });
    }

    public boolean startDocker(final String id, final String displayName, final DockerRef ref) {
        if (!begin(displayName)) return false;
        executor.execute(() -> {
            DistroManager.Distro result = null;
            boolean cancelled = false;
            String error = null;
            try {
                result = RootfsInstaller.installDocker(appContext, id, displayName, ref,
                    (status, detail, indeterminate, permille) -> publishProgress(displayName, status, detail, indeterminate, permille),
                    cancelFlag::get);
                register(result);
            } catch (ParallelDownloader.CancelledException ce) {
                cancelled = true;
            } catch (Throwable t) {
                if (cancelFlag.get() && isCancelledError(t)) cancelled = true;
                else error = friendlyError(t);
            }
            finish(result, cancelled, error);
        });
        return true;
    }

    public boolean startUrl(final String id, final String displayName, final String url) {
        if (!begin(displayName)) return false;
        executor.execute(() -> {
            DistroManager.Distro result = null;
            boolean cancelled = false;
            String error = null;
            File temp = null;
            try {
                Prefs prefs = Prefs.get(appContext);
                File cache = WorminalDirs.importsCache(appContext);
                temp = new File(cache, "url-" + FileUtilsX.shortHash(url + ":" + System.nanoTime()) + ".rootfs");
                final File downloadFile = temp;
                String progressStatus = appContext.getString(R.string.progress_downloading, displayName);
                final long[] lastUi = {0L};
                ParallelDownloader.download(url, null, downloadFile, -1, prefs.isNetworkTurbo() ? 4 : 1,
                    (done, total) -> {
                        long now = System.currentTimeMillis();
                        if (now - lastUi[0] < 130 && (total <= 0 || done < total)) return;
                        lastUi[0] = now;
                        boolean indeterminate = total <= 0;
                        int permille = indeterminate ? 250 : (int) (550 * Math.min(1.0, done / (double) total));
                        String detail = indeterminate ? FileUtilsX.humanBytes(done)
                            : FileUtilsX.humanBytes(done) + " / " + FileUtilsX.humanBytes(total);
                        publishProgress(displayName, progressStatus, detail, indeterminate, permille);
                    }, cancelFlag::get);
                if (cancelFlag.get()) throw new ParallelDownloader.CancelledException();
                final File downloaded = temp;
                result = RootfsInstaller.installArchive(appContext, downloaded, id, displayName, url, false,
                    (status, detail, indeterminate, permille) -> publishProgress(displayName, status, detail,
                        indeterminate, 560 + (int) (permille * 0.44)),
                    cancelFlag::get);
                register(result);
            } catch (ParallelDownloader.CancelledException ce) {
                cancelled = true;
            } catch (Throwable t) {
                if (cancelFlag.get() && isCancelledError(t)) cancelled = true;
                else error = friendlyError(t);
            } finally {
                if (temp != null) temp.delete();
            }
            finish(result, cancelled, error);
        });
        return true;
    }

    public boolean startArchive(final String id, final String displayName, final String sourceLabel, final Uri uri) {
        if (!begin(displayName)) return false;
        executor.execute(() -> {
            DistroManager.Distro result = null;
            boolean cancelled = false;
            String error = null;
            File temp = null;
            try {
                File cache = WorminalDirs.importsCache(appContext);
                temp = new File(cache, "import-" + FileUtilsX.shortHash(sourceLabel + ":" + System.nanoTime()) + ".rootfs");
                String preparing = appContext.getString(R.string.importing_file);
                publishProgress(displayName, preparing, sourceLabel, true, 30);
                ContentResolver resolver = appContext.getContentResolver();
                try (InputStream in = resolver.openInputStream(uri)) {
                    if (in == null) throw new IOException("Could not open selected file");
                    try (OutputStream out = new FileOutputStream(temp)) {
                        byte[] buffer = new byte[65536];
                        long total = 0;
                        long last = 0;
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            if (cancelFlag.get()) throw new ParallelDownloader.CancelledException();
                            out.write(buffer, 0, read);
                            total += read;
                            long now = System.currentTimeMillis();
                            if (now - last > 140) {
                                last = now;
                                publishProgress(displayName, preparing, FileUtilsX.humanBytes(total), true, 120);
                            }
                        }
                        out.flush();
                    }
                }
                if (cancelFlag.get()) throw new ParallelDownloader.CancelledException();
                final File archive = temp;
                result = RootfsInstaller.installArchive(appContext, archive, id, displayName, sourceLabel, false,
                    (status, detail, indeterminate, permille) -> publishProgress(displayName, status, detail,
                        indeterminate, 150 + (int) (permille * 0.85)),
                    cancelFlag::get);
                register(result);
            } catch (ParallelDownloader.CancelledException ce) {
                cancelled = true;
            } catch (Throwable t) {
                if (cancelFlag.get() && isCancelledError(t)) cancelled = true;
                else error = friendlyError(t);
            } finally {
                if (temp != null) temp.delete();
            }
            finish(result, cancelled, error);
        });
        return true;
    }

    private boolean begin(String displayName) {
        synchronized (lock) {
            if (state.running) return false;
            cancelFlag.set(false);
            State s = new State();
            s.running = true;
            s.title = appContext.getString(R.string.progress_title);
            s.distroName = displayName;
            s.status = appContext.getString(R.string.progress_fetching_manifest);
            s.detail = displayName == null ? "" : displayName;
            s.indeterminate = true;
            s.permille = 0;
            state = s;
        }
        mainHandler.post(() -> {
            Listener l = listener;
            if (l != null) l.onInstallStateChanged(getState());
        });
        try {
            WorminalService.ensureRunning(appContext);
        } catch (Throwable ignored) {
        }
        return true;
    }

    private void register(DistroManager.Distro distro) {
        if (distro == null) return;
        DistroManager manager = new DistroManager(appContext);
        manager.addOrUpdate(distro);
        manager.setActive(distro.id);
    }

    private void publishProgress(String displayName, String status, String detail, boolean indeterminate, int permille) {
        if (!state.running) return;
        State s = copyState();
        s.distroName = displayName;
        s.status = status;
        s.detail = detail;
        s.indeterminate = indeterminate;
        s.permille = Math.max(0, Math.min(1000, permille));
        state = s;
        mainHandler.post(() -> {
            Listener l = listener;
            if (l != null) l.onInstallStateChanged(getState());
        });
    }

    private void finish(DistroManager.Distro distro, boolean cancelled, String error) {
        State s = copyState();
        s.running = false;
        s.cancelling = false;
        s.detail = "";
        state = s;
        try {
            if (SessionManagerHolder.hasSessions()) {
                WorminalService.refresh(appContext);
            } else {
                WorminalService.stop(appContext);
            }
        } catch (Throwable ignored) {
        }
        mainHandler.post(() -> {
            Listener l = listener;
            if (l != null) {
                l.onInstallStateChanged(getState());
                l.onInstallFinished(distro, cancelled, error);
            }
        });
    }

    private State copyState() {
        State s = state;
        State copy = new State();
        copy.running = s.running;
        copy.title = s.title;
        copy.distroName = s.distroName;
        copy.status = s.status;
        copy.detail = s.detail;
        copy.indeterminate = s.indeterminate;
        copy.permille = s.permille;
        copy.cancelling = s.cancelling;
        return copy;
    }

    private static boolean isCancelledError(Throwable t) {
        Throwable cur = t;
        int guard = 0;
        while (cur != null && guard++ < 10) {
            if (cur instanceof ParallelDownloader.CancelledException) return true;
            cur = cur.getCause();
        }
        return false;
    }

    private static String friendlyError(Throwable t) {
        String msg = t == null ? null : t.getMessage();
        if (msg == null || msg.trim().isEmpty()) msg = t == null ? "Unknown error" : t.getClass().getSimpleName();
        // Unwrap common wrapper messages.
        int idx = msg.lastIndexOf("Installation failed: ");
        if (idx >= 0) msg = msg.substring(idx + "Installation failed: ".length());
        return msg.trim();
    }

    // ---------------------------------------------------------------------
    // Naming helpers
    // ---------------------------------------------------------------------

    public static String makeId(String base, String key) {
        String b = FileUtilsX.sanitizeId(base);
        if (b.length() > 26) b = b.substring(0, 26);
        b = b.replaceAll("[-.]+$", "");
        if (b.isEmpty()) b = "distro";
        return b + "-" + FileUtilsX.shortHash(key);
    }

    public static String dockerDisplayName(DockerRef ref) {
        return ref.displayRepo + ":" + ref.tag;
    }

    public static String dockerId(DockerRef ref) {
        String last = ref.apiRepo;
        int slash = last.lastIndexOf('/');
        if (slash >= 0) last = last.substring(slash + 1);
        String base = last + "-" + ref.tag;
        return makeId(base, ref.registryReference());
    }

    public static String nameFromUrl(String url) {
        try {
            URI uri = URI.create(url.trim());
            String path = uri.getPath();
            if (path == null) return "Imported rootfs";
            String[] parts = path.split("/");
            String last = "";
            for (int i = parts.length - 1; i >= 0; i--) {
                if (!parts[i].isEmpty()) {
                    last = parts[i];
                    break;
                }
            }
            try {
                last = URLDecoder.decode(last, "UTF-8");
            } catch (Throwable ignored) {
            }
            last = stripArchiveSuffix(last);
            if (last.isEmpty()) return "Imported rootfs";
            if (last.length() > 40) last = last.substring(0, 40);
            return last;
        } catch (Throwable t) {
            return "Imported rootfs";
        }
    }

    public static String stripArchiveSuffix(String name) {
        if (name == null) return "";
        String lower = name.toLowerCase(Locale.ROOT);
        String[] suffixes = {".tar.gz", ".tar.xz", ".tar.zst", ".tar.bz2", ".tar.lz4", ".tgz", ".txz", ".tzst", ".tar", ".rootfs", ".img"};
        for (String s : suffixes) {
            if (lower.endsWith(s)) return name.substring(0, name.length() - s.length());
        }
        return name;
    }

    /** Tiny indirection to avoid a hard circular dependency in initialization order. */
    private static final class SessionManagerHolder {
        static boolean hasSessions() {
            return com.worminal.app.terminal.SessionManager.getInstance().getSessionCount() > 0;
        }
    }
}

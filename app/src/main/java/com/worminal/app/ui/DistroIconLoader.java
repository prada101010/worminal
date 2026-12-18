package com.worminal.app.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import com.worminal.app.R;
import com.worminal.app.distro.DockerHubClient;
import com.worminal.app.distro.DockerRef;
import com.worminal.app.net.Http;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class DistroIconLoader implements AutoCloseable {
    private static final long CACHE_AGE = 24 * 60 * 60 * 1000L;
    private static final int MAX_ICONS = 64;
    private static final int MAX_DOWNLOAD = 2 * 1024 * 1024;
    private final File directory;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> memory = new LruCache<>(MAX_ICONS);
    /* Main thread only. */
    private final Map<String, List<WeakReference<ImageView>>> pending = new HashMap<>();
    private final LruCache<String, Long> checked = new LruCache<>(MAX_ICONS);
    private final ExecutorService workers = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "worminal-icons");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean closed;

    DistroIconLoader(Context context) {
        directory = new File(context.getApplicationContext().getCacheDir(), "distro-icons");
    }

    void load(ImageView view, String ref, String iconUrl) {
        view.setImageResource(R.drawable.ic_terminal_logo);
        view.setTag(null);
        if (closed || ref == null) return;
        final String repo;
        try {
            repo = DockerRef.parse(ref).apiRepo;
        } catch (IllegalArgumentException e) {
            return;
        }
        view.setTag(repo);
        Bitmap cached = memory.get(repo);
        if (cached != null) view.setImageBitmap(cached);
        Long lastCheck = checked.get(repo);
        if (lastCheck != null && System.currentTimeMillis() - lastCheck < 60_000) return;
        List<WeakReference<ImageView>> waiters = pending.get(repo);
        if (waiters != null) {
            waiters.add(new WeakReference<>(view));
            return;
        }
        waiters = new ArrayList<>();
        waiters.add(new WeakReference<>(view));
        pending.put(repo, waiters);
        workers.execute(() -> fetch(repo, iconUrl));
    }

    private void fetch(String repo, String suppliedUrl) {
        /* DockerRef excludes '~', so this mapping preserves repository identity. */
        File file = new File(directory, repo.replace('/', '~') + ".png");
        Bitmap cached = BitmapFactory.decodeFile(file.getAbsolutePath());
        if (cached != null) deliver(repo, cached, false);
        Bitmap result = cached;
        try {
            if (cached == null || System.currentTimeMillis() - file.lastModified() >= CACHE_AGE) {
                String url = suppliedUrl != null ? suppliedUrl : new DockerHubClient().iconUrl(repo);
                if (!closed && url != null && url.startsWith("https://")) {
                    result = download(url);
                    if (!closed) save(file, result);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            /* Preserve cached icons while offline. */
        }
        deliver(repo, result, true);
    }

    private void deliver(String repo, Bitmap bitmap, boolean finished) {
        if (closed) return;
        main.post(() -> {
            if (closed) return;
            if (bitmap != null) memory.put(repo, bitmap);
            List<WeakReference<ImageView>> waiters = pending.get(repo);
            if (waiters != null && bitmap != null) {
                for (WeakReference<ImageView> waiter : waiters) {
                    ImageView view = waiter.get();
                    if (view != null && repo.equals(view.getTag())) view.setImageBitmap(bitmap);
                }
            }
            if (finished) {
                pending.remove(repo);
                checked.put(repo, System.currentTimeMillis());
            }
        });
    }

    private Bitmap download(String url) throws IOException {
        HttpURLConnection conn = Http.open(url, "GET", null, null, 8000, 8000);
        try {
            if (conn.getResponseCode() != 200) throw Http.statusError(conn);
            if (conn.getContentLengthLong() > MAX_DOWNLOAD) throw new IOException("Icon is too large");
            byte[] bytes;
            try (InputStream in = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    if (closed || out.size() + count > MAX_DOWNLOAD) throw new IOException("Icon download stopped");
                    out.write(buffer, 0, count);
                }
                bytes = out.toByteArray();
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("Unsupported icon format");
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 256) {
                options.inSampleSize *= 2;
            }
            options.inJustDecodeBounds = false;
            Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            if (bitmap == null) throw new IOException("Could not read icon");
            int longest = Math.max(bitmap.getWidth(), bitmap.getHeight());
            if (longest <= 128) return bitmap;
            Bitmap scaled = Bitmap.createScaledBitmap(bitmap,
                Math.max(1, bitmap.getWidth() * 128 / longest),
                Math.max(1, bitmap.getHeight() * 128 / longest), true);
            if (scaled != bitmap) bitmap.recycle();
            return scaled;
        } finally {
            conn.disconnect();
        }
    }

    private synchronized void save(File file, Bitmap bitmap) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) return;
        File part = new File(directory, file.getName() + ".part");
        try {
            try (FileOutputStream out = new FileOutputStream(part)) {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return;
            }
            if (!part.renameTo(file)) return;
            File[] files = directory.listFiles((dir, name) -> name.endsWith(".png"));
            if (files != null && files.length > MAX_ICONS) {
                Arrays.sort(files, Comparator.comparingLong(File::lastModified));
                for (int i = 0; i < files.length - MAX_ICONS; i++) files[i].delete();
            }
        } finally {
            part.delete();
        }
    }

    @Override
    public void close() {
        closed = true;
        workers.shutdownNow();
        main.removeCallbacksAndMessages(null);
        pending.clear();
        memory.evictAll();
        checked.evictAll();
    }
}

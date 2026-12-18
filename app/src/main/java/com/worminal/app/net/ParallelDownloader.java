package com.worminal.app.net;

import com.worminal.app.util.FileUtilsX;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Multi-connection HTTP downloader with Range support and clean fallback to a single stream when a
 * server ignores Range requests. Used for Docker layers and direct rootfs downloads.
 */
public final class ParallelDownloader {

    public interface ProgressListener {
        void onProgress(long bytesDone, long totalBytes);
    }

    public interface CancelSignal {
        boolean isCancelled();
    }

    public static class CancelledException extends IOException {
        public CancelledException() {
            super("Download cancelled");
        }
    }

    private static final long MULTIPART_THRESHOLD = 512 * 1024L;

    private ParallelDownloader() {}

    public static void download(String url, Map<String, String> headers, File dest, long expectedSize,
                                int connections, ProgressListener listener, CancelSignal cancel)
        throws IOException {
        if (dest == null) throw new IOException("Destination is null");
        File parent = dest.getParentFile();
        if (parent != null) FileUtilsX.mkdirs(parent);
        File part = new File(parent, dest.getName() + ".part");
        if (part.exists()) part.delete();

        if (cancel != null && cancel.isCancelled()) throw new CancelledException();

        long total = expectedSize;
        if (total <= 0 && connections > 1) {
            total = probeSize(url, headers, cancel);
        }
        if (total > 0 && connections > 1 && total >= MULTIPART_THRESHOLD) {
            int chunks = (int) Math.min(connections, Math.max(1, (total + 1024 * 1024 - 1) / (1024 * 1024)));
            if (chunks > 1) {
                boolean ok = downloadRanged(url, headers, part, total, chunks, listener, cancel);
                if (ok) {
                    finish(part, dest, total);
                    return;
                }
                if (part.exists()) part.delete();
                if (cancel != null && cancel.isCancelled()) throw new CancelledException();
            }
        }
        downloadSingle(url, headers, part, total, listener, cancel);
        finish(part, dest, total);
    }

    private static void finish(File part, File dest, long expectedSize) throws IOException {
        if (expectedSize > 0 && part.length() != expectedSize) {
            long len = part.length();
            part.delete();
            throw new IOException("Download incomplete: got " + len + " of " + expectedSize + " bytes");
        }
        if (dest.exists()) dest.delete();
        if (!part.renameTo(dest)) {
            FileUtilsX.copyFile(part, dest);
            part.delete();
        }
    }

    private static long probeSize(String url, Map<String, String> headers, CancelSignal cancel) {
        HttpURLConnection conn = null;
        try {
            conn = Http.open(url, "GET", headers, "bytes=0-0");
            int code = conn.getResponseCode();
            if (code == 206 || code == 200) {
                String contentRange = conn.getHeaderField("Content-Range");
                if (contentRange != null) {
                    int slash = contentRange.lastIndexOf('/');
                    if (slash >= 0) {
                        String size = contentRange.substring(slash + 1).trim();
                        if (!"*".equals(size)) return Long.parseLong(size);
                    }
                }
                long len = conn.getContentLengthLong();
                if (len > 0) return len;
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return -1;
    }

    private static boolean downloadRanged(final String url, final Map<String, String> headers, final File part,
                                          final long total, int chunks, final ProgressListener listener,
                                          final CancelSignal cancel) throws IOException {
        final long chunkSize = (total + chunks - 1) / chunks;
        try (RandomAccessFile raf = new RandomAccessFile(part, "rw")) {
            raf.setLength(total);
        }

        final AtomicLong done = new AtomicLong(0);
        final AtomicBoolean fallback = new AtomicBoolean(false);
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Object progressLock = new Object();
        final long[] lastReport = {0L};

        ThreadFactory tf = r -> {
            Thread t = new Thread(r, "worminal-download");
            t.setDaemon(true);
            return t;
        };
        ExecutorService pool = Executors.newFixedThreadPool(chunks, tf);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < chunks; i++) {
            final long start = i * chunkSize;
            final long end = Math.min(total - 1, start + chunkSize - 1);
            if (start > end) break;
            futures.add(pool.submit(() -> {
                try {
                    downloadChunk(url, headers, part, start, end, done, total, listener, cancel,
                        fallback, failure, progressLock, lastReport);
                } catch (Throwable t) {
                    if (fallback.get()) return;
                    failure.compareAndSet(null, t);
                }
            }));
        }

        pool.shutdown();
        boolean interrupted = false;
        for (Future<?> f : futures) {
            while (true) {
                try {
                    f.get();
                    break;
                } catch (InterruptedException ie) {
                    interrupted = true;
                    if (cancel != null) {
                        fallback.set(false);
                    }
                } catch (Exception e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    failure.compareAndSet(null, cause);
                    break;
                }
            }
        }
        try {
            pool.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            interrupted = true;
        }
        if (interrupted) Thread.currentThread().interrupt();
        pool.shutdownNow();

        if (cancel != null && cancel.isCancelled()) throw new CancelledException();
        if (fallback.get()) return false;
        Throwable err = failure.get();
        if (err != null) {
            if (err instanceof CancelledException) throw (CancelledException) err;
            if (err instanceof IOException) throw (IOException) err;
            throw new IOException("Download failed: " + err.getMessage(), err);
        }
        if (done.get() != total) {
            throw new IOException("Download incomplete: " + done.get() + " of " + total + " bytes");
        }
        return true;
    }

    private static void downloadChunk(String url, Map<String, String> headers, File part, long start, long end,
                                      AtomicLong done, long total, ProgressListener listener, CancelSignal cancel,
                                      AtomicBoolean fallback, AtomicReference<Throwable> failure,
                                      Object progressLock, long[] lastReport) throws IOException {
        HttpURLConnection conn = null;
        try {
            if (cancel != null && cancel.isCancelled()) throw new CancelledException();
            conn = Http.open(url, "GET", headers, "bytes=" + start + "-" + end);
            int code = conn.getResponseCode();
            if (code == 200) {
                // Server ignored Range; signal caller to switch to a single-stream download.
                fallback.set(true);
                return;
            }
            if (code != 206) {
                String error = Http.readError(conn);
                throw new IOException("HTTP " + code + (error.isEmpty() ? "" : ": " + Http.trimError(error)));
            }
            long expected = end - start + 1;
            long written = 0;
            try (InputStream in = conn.getInputStream(); RandomAccessFile raf = new RandomAccessFile(part, "rw")) {
                raf.seek(start);
                byte[] buffer = new byte[65536];
                int read;
                while (written < expected && (read = in.read(buffer, 0, (int) Math.min(buffer.length, expected - written))) != -1) {
                    if (cancel != null && cancel.isCancelled()) throw new CancelledException();
                    if (fallback.get()) return;
                    raf.write(buffer, 0, read);
                    written += read;
                    long nowDone = done.addAndGet(read);
                    reportProgress(nowDone, total, listener, progressLock, lastReport, false);
                }
            }
            if (written != expected) {
                if (fallback.get()) return;
                throw new IOException("Chunk incomplete: " + written + " of " + expected + " bytes");
            }
            reportProgress(done.get(), total, listener, progressLock, lastReport, true);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void reportProgress(long done, long total, ProgressListener listener, Object lock,
                                       long[] lastReport, boolean force) {
        if (listener == null) return;
        synchronized (lock) {
            long now = System.currentTimeMillis();
            if (!force && now - lastReport[0] < 120 && done < total) return;
            lastReport[0] = now;
            try {
                listener.onProgress(done, total);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void downloadSingle(String url, Map<String, String> headers, File part, long expectedSize,
                                       ProgressListener listener, CancelSignal cancel) throws IOException {
        HttpURLConnection conn = null;
        try {
            if (cancel != null && cancel.isCancelled()) throw new CancelledException();
            conn = Http.open(url, "GET", headers, null);
            int code = conn.getResponseCode();
            if (code != 200 && code != 206) {
                String error = Http.readError(conn);
                throw new IOException("HTTP " + code + (error.isEmpty() ? "" : ": " + Http.trimError(error)));
            }
            long total = expectedSize > 0 ? expectedSize : conn.getContentLengthLong();
            long done = 0;
            long lastReport = 0;
            try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[65536];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (cancel != null && cancel.isCancelled()) throw new CancelledException();
                    out.write(buffer, 0, read);
                    done += read;
                    if (listener != null) {
                        long now = System.currentTimeMillis();
                        if (now - lastReport > 120 || (total > 0 && done >= total)) {
                            lastReport = now;
                            try {
                                listener.onProgress(done, total);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
                out.flush();
            }
            if (listener != null) {
                try {
                    listener.onProgress(done, total > 0 ? total : done);
                } catch (Throwable ignored) {
                }
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}

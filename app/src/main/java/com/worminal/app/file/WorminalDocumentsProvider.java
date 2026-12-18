package com.worminal.app.file;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;

import com.worminal.app.R;
import com.worminal.app.distro.DistroManager;
import com.worminal.app.util.FileUtilsX;
import com.worminal.app.util.WorminalDirs;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Storage Access Framework provider exposing Worminal Home (shared /root) and each installed
 * distro's root filesystem to Android file managers.
 */
public class WorminalDocumentsProvider extends DocumentsProvider {

    public static final String ROOT_HOME = "home";
    public static final String PREFIX_DISTRO = "distro-";
    private static final String AUTHORITY_SUFFIX = ".documents";

    private static final String[] DEFAULT_ROOT_PROJECTION = {
        Root.COLUMN_ROOT_ID,
        Root.COLUMN_DOCUMENT_ID,
        Root.COLUMN_TITLE,
        Root.COLUMN_SUMMARY,
        Root.COLUMN_FLAGS,
        Root.COLUMN_ICON,
        Root.COLUMN_AVAILABLE_BYTES
    };

    private static final String[] DEFAULT_DOCUMENT_PROJECTION = {
        Document.COLUMN_DOCUMENT_ID,
        Document.COLUMN_MIME_TYPE,
        Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_LAST_MODIFIED,
        Document.COLUMN_FLAGS,
        Document.COLUMN_SIZE
    };

    private String authority() {
        return getContext().getPackageName() + AUTHORITY_SUFFIX;
    }

    public static void notifyRootsChanged(Context context) {
        try {
            String authority = context.getPackageName() + AUTHORITY_SUFFIX;
            context.getContentResolver().notifyChange(DocumentsContract.buildRootsUri(authority), null);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public boolean onCreate() {
        try {
            WorminalDirs.ensureBaseDirs(getContext());
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static final class Target {
        final String rootId;     // "home" or "distro-<id>"
        final String distroId;   // null for home
        final File baseDir;
        final String relPath;    // normalized relative path, "" for root
        final File file;
        final boolean isRoot;

        Target(String rootId, String distroId, File baseDir, String relPath, File file, boolean isRoot) {
            this.rootId = rootId;
            this.distroId = distroId;
            this.baseDir = baseDir;
            this.relPath = relPath;
            this.file = file;
            this.isRoot = isRoot;
        }
    }

    private static final class Row {
        String documentId;
        String mimeType;
        String displayName;
        long lastModified;
        int flags;
        Long size;

        Row(String documentId, String mimeType, String displayName, long lastModified, int flags, Long size) {
            this.documentId = documentId;
            this.mimeType = mimeType;
            this.displayName = displayName;
            this.lastModified = lastModified;
            this.flags = flags;
            this.size = size;
        }
    }

    private Target resolve(String documentId) throws FileNotFoundException {
        if (documentId == null || documentId.isEmpty()) throw new FileNotFoundException("Empty document id");
        Context context = getContext();
        if (ROOT_HOME.equals(documentId)) {
            File home = WorminalDirs.home(context);
            ensureDir(home);
            return new Target(ROOT_HOME, null, home, "", home, true);
        }
        if (documentId.startsWith("home:")) {
            String rel = normalizeRelative(documentId.substring("home:".length()));
            File home = WorminalDirs.home(context);
            ensureDir(home);
            File file = safeFile(context, home, rel, false);
            return new Target(ROOT_HOME, null, home, rel, file, rel.isEmpty());
        }
        if (documentId.startsWith(PREFIX_DISTRO)) {
            int colon = documentId.indexOf(':', PREFIX_DISTRO.length());
            String distroId;
            String relRaw;
            if (colon < 0) {
                distroId = documentId.substring(PREFIX_DISTRO.length());
                relRaw = "";
            } else {
                distroId = documentId.substring(PREFIX_DISTRO.length(), colon);
                relRaw = documentId.substring(colon + 1);
            }
            if (distroId.isEmpty()) throw new FileNotFoundException("Invalid distro document id");
            DistroManager manager = new DistroManager(context);
            DistroManager.Distro distro = manager.get(distroId);
            if (distro == null) throw new FileNotFoundException("Unknown distro: " + distroId);
            File base = WorminalDirs.rootfs(context, distroId);
            if (!base.isDirectory()) throw new FileNotFoundException("Distro rootfs missing");
            String rel = normalizeRelative(relRaw);
            File file = safeFile(context, base, rel, false);
            String rootId = PREFIX_DISTRO + distroId;
            return new Target(rootId, distroId, base, rel, file, rel.isEmpty());
        }
        throw new FileNotFoundException("Unknown document: " + documentId);
    }

    private static String normalizeRelative(String raw) throws FileNotFoundException {
        if (raw == null) return "";
        if (raw.indexOf('\0') >= 0) throw new FileNotFoundException("Invalid path");
        String value = raw;
        while (value.startsWith("/")) value = value.substring(1);
        while (value.endsWith("/") && !value.isEmpty()) value = value.substring(0, value.length() - 1);
        if (value.isEmpty()) return "";
        List<String> parts = new ArrayList<>();
        for (String seg : value.split("/")) {
            if (seg.isEmpty() || ".".equals(seg)) continue;
            if ("..".equals(seg)) throw new FileNotFoundException("Path traversal not allowed");
            if (seg.length() > 255) throw new FileNotFoundException("Path component too long");
            parts.add(seg);
        }
        return joinParts(parts);
    }

    private static String joinParts(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private static String joinRel(String parentRel, String name) {
        return parentRel == null || parentRel.isEmpty() ? name : parentRel + "/" + name;
    }

    private static void ensureDir(File dir) throws FileNotFoundException {
        if (dir.isDirectory()) return;
        try {
            FileUtilsX.mkdirs(dir);
        } catch (IOException e) {
            throw new FileNotFoundException("Cannot create storage root");
        }
        if (!dir.isDirectory()) throw new FileNotFoundException("Cannot create storage root");
    }

    /**
     * Builds a File below baseDir and guarantees its canonical path stays inside baseDir, so
     * symlinks inside the home folder or rootfs cannot escape Worminal's storage.
     */
    private static File safeFile(Context context, File baseDir, String rel, boolean allowMissing) throws FileNotFoundException {
        File base;
        try {
            base = baseDir.getCanonicalFile();
        } catch (IOException e) {
            throw new FileNotFoundException("Cannot resolve storage root");
        }
        File candidate = rel.isEmpty() ? base : new File(base, rel);
        File canonical;
        try {
            canonical = candidate.getCanonicalFile();
        } catch (IOException e) {
            throw new FileNotFoundException("Cannot resolve path");
        }
        String basePath = base.getPath();
        String candidatePath = canonical.getPath();
        boolean inside = candidatePath.equals(basePath)
            || candidatePath.startsWith(basePath + File.separator);
        if (!inside) throw new FileNotFoundException("Path escapes storage root");
        if (!allowMissing && !candidate.exists()) throw new FileNotFoundException("Document not found: " + rel);
        return candidate;
    }

    private static boolean isSafeFile(File baseDir, File candidate) {
        try {
            String base = baseDir.getCanonicalPath();
            String path = candidate.getCanonicalPath();
            return path.equals(base) || path.startsWith(base + File.separator);
        } catch (IOException e) {
            return false;
        }
    }

    private String docId(Target parent, String childName) {
        String rel = joinRel(parent.relPath, childName);
        return rel.isEmpty() ? parent.rootId : parent.rootId + ":" + rel;
    }

    private Row rowFor(Target target) {
        String displayName;
        if (target.isRoot) {
            if (ROOT_HOME.equals(target.rootId)) {
                displayName = getContext().getString(R.string.storage_title);
            } else {
                DistroManager.Distro d = new DistroManager(getContext()).get(target.distroId);
                String name = d != null ? d.name : target.distroId;
                displayName = getContext().getString(R.string.provider_distro_title, name);
            }
        } else {
            displayName = target.file.getName();
        }
        String mime = mimeType(target.file);
        boolean isDir = Document.MIME_TYPE_DIR.equals(mime);
        int flags = flagsFor(target.isRoot, isDir);
        long modified = target.isRoot ? 0 : target.file.lastModified();
        Long size = isDir ? null : Long.valueOf(target.file.length());
        String id = target.isRoot ? target.rootId : target.rootId + ":" + target.relPath;
        return new Row(id, mime, displayName, modified, flags, size);
    }

    private static int flagsFor(boolean isRoot, boolean isDir) {
        if (isRoot) {
            return Document.FLAG_DIR_SUPPORTS_CREATE;
        }
        int flags = Document.FLAG_SUPPORTS_DELETE
            | Document.FLAG_SUPPORTS_RENAME
            | Document.FLAG_SUPPORTS_REMOVE
            | Document.FLAG_SUPPORTS_MOVE
            | Document.FLAG_SUPPORTS_COPY;
        if (isDir) {
            flags |= Document.FLAG_DIR_SUPPORTS_CREATE;
        } else {
            flags |= Document.FLAG_SUPPORTS_WRITE;
        }
        return flags;
    }

    private static String mimeType(File file) {
        if (file.isDirectory()) return Document.MIME_TYPE_DIR;
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        if (!ext.isEmpty()) {
            String known = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (known != null) return known;
        }
        if (isKnownTextExtension(ext) || isKnownTextName(name)) return "text/plain";
        return "application/octet-stream";
    }

    private static boolean isKnownTextExtension(String ext) {
        switch (ext) {
            case "sh":
            case "bash":
            case "zsh":
            case "conf":
            case "cfg":
            case "ini":
            case "toml":
            case "properties":
            case "log":
            case "md":
            case "markdown":
            case "yml":
            case "yaml":
            case "json":
            case "jsonl":
            case "xml":
            case "c":
            case "h":
            case "cc":
            case "cpp":
            case "hpp":
            case "py":
            case "js":
            case "mjs":
            case "ts":
            case "rs":
            case "go":
            case "rb":
            case "php":
            case "pl":
            case "lua":
            case "sql":
            case "list":
            case "sources":
            case "lock":
            case "env":
            case "service":
            case "desktop":
            case "rules":
            case "txt":
            case "csv":
            case "tsv":
                return true;
            default:
                return false;
        }
    }

    private static boolean isKnownTextName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.equals("hosts") || n.equals("hostname") || n.equals("resolv.conf") || n.equals("passwd")
            || n.equals("group") || n.equals("fstab") || n.equals("shells") || n.equals("os-release")
            || n.equals("lsb-release") || n.equals("profile") || n.equals("bashrc") || n.equals("bash_profile")
            || n.equals("dockerfile") || n.equals("makefile") || n.equals("license") || n.equals("readme");
    }

    private MatrixCursor cursorForRows(String[] projection, List<Row> rows) {
        String[] cols = projection != null ? projection : DEFAULT_DOCUMENT_PROJECTION;
        MatrixCursor cursor = new MatrixCursor(cols);
        for (Row row : rows) {
            Object[] values = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                String col = cols[i];
                Object value = null;
                if (Document.COLUMN_DOCUMENT_ID.equals(col)) value = row.documentId;
                else if (Document.COLUMN_MIME_TYPE.equals(col)) value = row.mimeType;
                else if (Document.COLUMN_DISPLAY_NAME.equals(col)) value = row.displayName;
                else if (Document.COLUMN_LAST_MODIFIED.equals(col)) value = row.lastModified > 0 ? row.lastModified : null;
                else if (Document.COLUMN_FLAGS.equals(col)) value = row.flags;
                else if (Document.COLUMN_SIZE.equals(col)) value = row.size;
                else if (Document.COLUMN_ICON.equals(col)) value = Document.MIME_TYPE_DIR.equals(row.mimeType)
                    ? R.drawable.ic_folder : R.drawable.ic_terminal_logo;
                values[i] = value;
            }
            cursor.addRow(values);
        }
        return cursor;
    }

    @Override
    public Cursor queryRoots(String[] projection) throws FileNotFoundException {
        String[] cols = projection != null ? projection : DEFAULT_ROOT_PROJECTION;
        MatrixCursor result = new MatrixCursor(cols);
        Context context = getContext();

        List<RootRow> roots = new ArrayList<>();
        File home = WorminalDirs.home(context);
        roots.add(new RootRow(ROOT_HOME, ROOT_HOME,
            context.getString(R.string.storage_title),
            context.getString(R.string.provider_home_summary),
            Root.FLAG_SUPPORTS_CREATE | Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_IS_CHILD,
            R.drawable.ic_folder,
            availableBytes(home)));

        DistroManager manager = new DistroManager(context);
        for (DistroManager.Distro distro : manager.getInstalled()) {
            String rootId = PREFIX_DISTRO + distro.id;
            roots.add(new RootRow(rootId, rootId,
                context.getString(R.string.provider_distro_title, distro.name),
                context.getString(R.string.provider_distro_summary, distro.name),
                Root.FLAG_SUPPORTS_CREATE | Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_IS_CHILD,
                R.drawable.ic_terminal_logo,
                availableBytes(WorminalDirs.rootfs(context, distro.id))));
        }

        for (RootRow root : roots) {
            Object[] values = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) {
                String col = cols[i];
                Object value = null;
                if (Root.COLUMN_ROOT_ID.equals(col)) value = root.rootId;
                else if (Root.COLUMN_DOCUMENT_ID.equals(col)) value = root.documentId;
                else if (Root.COLUMN_TITLE.equals(col)) value = root.title;
                else if (Root.COLUMN_SUMMARY.equals(col)) value = root.summary;
                else if (Root.COLUMN_FLAGS.equals(col)) value = root.flags;
                else if (Root.COLUMN_ICON.equals(col)) value = root.icon;
                else if (Root.COLUMN_AVAILABLE_BYTES.equals(col)) value = root.availableBytes;
                values[i] = value;
            }
            result.addRow(values);
        }
        return result;
    }

    private static final class RootRow {
        final String rootId;
        final String documentId;
        final String title;
        final String summary;
        final int flags;
        final int icon;
        final long availableBytes;

        RootRow(String rootId, String documentId, String title, String summary, int flags, int icon, long availableBytes) {
            this.rootId = rootId;
            this.documentId = documentId;
            this.title = title;
            this.summary = summary;
            this.flags = flags;
            this.icon = icon;
            this.availableBytes = availableBytes;
        }
    }

    private static long availableBytes(File dir) {
        try {
            StatFs stat = new StatFs(dir.getAbsolutePath());
            return stat.getAvailableBytes();
        } catch (Throwable t) {
            return -1;
        }
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        Target target = resolve(documentId);
        List<Row> rows = new ArrayList<>();
        rows.add(rowFor(target));
        return cursorForRows(projection, rows);
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
        throws FileNotFoundException {
        Target parent = resolve(parentDocumentId);
        if (!parent.file.isDirectory()) throw new FileNotFoundException("Not a directory");
        File[] children = parent.file.listFiles();
        List<Row> rows = new ArrayList<>();
        if (children != null) {
            List<File> sorted = new ArrayList<>();
            for (File child : children) {
                if (!isSafeFile(parent.baseDir, child)) continue;
                sorted.add(child);
            }
            Collections.sort(sorted, (a, b) -> {
                boolean ad = a.isDirectory();
                boolean bd = b.isDirectory();
                if (ad != bd) return ad ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            });
            for (File child : sorted) {
                String rel = joinRel(parent.relPath, child.getName());
                Target t = new Target(parent.rootId, parent.distroId, parent.baseDir, rel, child, false);
                rows.add(rowFor(t));
            }
        }
        return cursorForRows(projection, rows);
    }

    @Override
    public Cursor querySearchDocuments(String rootId, String query, String[] projection)
        throws FileNotFoundException {
        Target root = resolve(rootId);
        List<Row> rows = new ArrayList<>();
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty() || !root.file.isDirectory()) {
            return cursorForRows(projection, rows);
        }
        searchRecursive(root, root.file, needle, rows, 0, new int[]{0}, new HashSet<>());
        return cursorForRows(projection, rows);
    }

    private void searchRecursive(Target root, File dir, String needle, List<Row> rows,
                                 int depth, int[] visited, Set<String> seen) {
        if (depth > 8 || rows.size() >= 150 || visited[0] > 20000) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        List<File> sorted = new ArrayList<>();
        for (File child : children) {
            if (isSafeFile(root.baseDir, child)) sorted.add(child);
        }
        Collections.sort(sorted, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File child : sorted) {
            if (rows.size() >= 150 || visited[0] > 20000) return;
            visited[0]++;
            String rel = root.relPath.isEmpty() ? child.getName() : root.relPath + "/" + child.getName();
            // Build rel incrementally from the actual directory path would be wrong for nested
            // recursion, so derive it from the canonical base path instead.
            String derivedRel = relativeToBase(root.baseDir, child);
            if (derivedRel == null) continue;
            if (child.getName().toLowerCase(Locale.ROOT).contains(needle)) {
                Target t = new Target(root.rootId, root.distroId, root.baseDir, derivedRel, child, false);
                rows.add(rowFor(t));
            }
            if (child.isDirectory() && !FileUtilsX.isSymlink(child)) {
                String key = child.getAbsolutePath();
                if (seen.add(key)) {
                    searchRecursive(root, child, needle, rows, depth + 1, visited, seen);
                }
            }
        }
    }

    private static String relativeToBase(File baseDir, File file) {
        try {
            String base = baseDir.getCanonicalPath();
            String path = file.getCanonicalPath();
            if (!path.startsWith(base + File.separator)) return null;
            return path.substring(base.length() + 1).replace(File.separatorChar, '/');
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
        throws FileNotFoundException {
        if (signal != null && signal.isCanceled()) throw new android.os.OperationCanceledException();
        Target target = resolve(documentId);
        if (target.file.isDirectory()) throw new FileNotFoundException("Cannot open a directory");
        if (target.file == null || !target.file.exists()) throw new FileNotFoundException("File does not exist");
        int pfdMode;
        if ("r".equals(mode)) {
            pfdMode = ParcelFileDescriptor.MODE_READ_ONLY;
        } else if ("w".equals(mode) || "wt".equals(mode)) {
            pfdMode = ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE;
        } else if ("wa".equals(mode)) {
            pfdMode = ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_APPEND;
        } else if ("rw".equals(mode)) {
            pfdMode = ParcelFileDescriptor.MODE_READ_WRITE;
        } else if ("rwt".equals(mode)) {
            pfdMode = ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE;
        } else {
            pfdMode = ParcelFileDescriptor.MODE_READ_ONLY;
        }
        try {
            return ParcelFileDescriptor.open(target.file, pfdMode);
        } catch (FileNotFoundException e) {
            throw e;
        } catch (Throwable t) {
            FileNotFoundException fnf = new FileNotFoundException("Could not open file: " + t.getMessage());
            fnf.initCause(t);
            throw fnf;
        }
    }

    private static void validateDisplayName(String displayName) throws FileNotFoundException {
        if (displayName == null || displayName.isEmpty()) throw new FileNotFoundException("Empty name");
        if (".".equals(displayName) || "..".equals(displayName)) throw new FileNotFoundException("Invalid name");
        if (displayName.indexOf('/') >= 0 || displayName.indexOf('\0') >= 0) {
            throw new FileNotFoundException("Invalid name");
        }
        if (displayName.length() > 255) throw new FileNotFoundException("Name too long");
    }

    @Override
    public String createDocument(String parentDocumentId, String mimeType, String displayName)
        throws FileNotFoundException {
        validateDisplayName(displayName);
        Target parent = resolve(parentDocumentId);
        if (!parent.file.isDirectory()) throw new FileNotFoundException("Parent is not a directory");
        File target = new File(parent.file, displayName);
        if (!isSafeFile(parent.baseDir, target)) throw new FileNotFoundException("Invalid target path");
        if (target.exists() || FileUtilsX.isSymlink(target)) throw new FileNotFoundException("Already exists: " + displayName);
        boolean isDir = Document.MIME_TYPE_DIR.equals(mimeType);
        try {
            if (isDir) {
                if (!target.mkdirs()) throw new FileNotFoundException("Could not create folder");
                FileUtilsX.chmod(target, 0755);
            } else {
                File parentFile = target.getParentFile();
                if (parentFile != null && !parentFile.exists()) FileUtilsX.mkdirs(parentFile);
                if (!target.createNewFile()) throw new FileNotFoundException("Could not create file");
                FileUtilsX.chmod(target, 0644);
            }
        } catch (IOException e) {
            throw new FileNotFoundException("Could not create document: " + e.getMessage());
        }
        String newId = parent.rootId + ":" + joinRel(parent.relPath, displayName);
        notifyChanged(newId);
        notifyChanged(parentDocumentId);
        return newId;
    }

    @Override
    public void deleteDocument(String documentId) throws FileNotFoundException {
        Target target = resolve(documentId);
        if (target.isRoot) throw new FileNotFoundException("Cannot delete a storage root");
        String parentId = target.rootId + (parentRel(target.relPath).isEmpty() ? "" : ":" + parentRel(target.relPath));
        boolean ok = FileUtilsX.deleteRecursively(target.file);
        if (!ok) throw new FileNotFoundException("Could not delete " + documentId);
        notifyChanged(parentId);
        notifyChanged(documentId);
    }

    @Override
    public void removeDocument(String documentId, String parentDocumentId) throws FileNotFoundException {
        deleteDocument(documentId);
    }

    private static String parentRel(String rel) {
        int slash = rel.lastIndexOf('/');
        return slash < 0 ? "" : rel.substring(0, slash);
    }

    @Override
    public String renameDocument(String documentId, String displayName) throws FileNotFoundException {
        validateDisplayName(displayName);
        Target target = resolve(documentId);
        if (target.isRoot) throw new FileNotFoundException("Cannot rename a storage root");
        if (displayName.equals(target.file.getName())) return documentId;
        File parentDir = target.file.getParentFile();
        if (parentDir == null) throw new FileNotFoundException("No parent directory");
        File dest = new File(parentDir, displayName);
        if (!isSafeFile(target.baseDir, dest)) throw new FileNotFoundException("Invalid target path");
        if (dest.exists() || FileUtilsX.isSymlink(dest)) throw new FileNotFoundException("Target already exists");
        if (!target.file.renameTo(dest)) throw new FileNotFoundException("Rename failed");
        String newRel = joinRel(parentRel(target.relPath), displayName);
        String newId = target.rootId + ":" + newRel;
        notifyChanged(newId);
        notifyChanged(documentId);
        return newId;
    }

    @Override
    public String moveDocument(String sourceDocumentId, String sourceParentDocumentId, String targetParentDocumentId)
        throws FileNotFoundException {
        Target source = resolve(sourceDocumentId);
        if (source.isRoot) throw new FileNotFoundException("Cannot move a storage root");
        Target targetParent = resolve(targetParentDocumentId);
        if (!source.rootId.equals(targetParent.rootId)) throw new FileNotFoundException("Cannot move across roots");
        if (!targetParent.file.isDirectory()) throw new FileNotFoundException("Target is not a directory");
        if (isSameOrDescendant(source.file, targetParent.file)) {
            throw new FileNotFoundException("Cannot move a folder into itself");
        }
        File dest = new File(targetParent.file, source.file.getName());
        if (!isSafeFile(targetParent.baseDir, dest)) throw new FileNotFoundException("Invalid target path");
        if (dest.exists() || FileUtilsX.isSymlink(dest)) throw new FileNotFoundException("Target already exists");
        if (!source.file.renameTo(dest)) throw new FileNotFoundException("Move failed");
        String newId = targetParent.rootId + ":" + joinRel(targetParent.relPath, source.file.getName());
        notifyChanged(targetParentDocumentId);
        notifyChanged(sourceDocumentId);
        return newId;
    }

    private static boolean isSameOrDescendant(File ancestor, File candidate) {
        try {
            String a = ancestor.getCanonicalPath();
            String c = candidate.getCanonicalPath();
            return c.equals(a) || c.startsWith(a + File.separator);
        } catch (IOException e) {
            return true;
        }
    }

    @Override
    public String copyDocument(String sourceDocumentId, String targetParentDocumentId) throws FileNotFoundException {
        Target source = resolve(sourceDocumentId);
        if (source.isRoot) throw new FileNotFoundException("Cannot copy a storage root");
        Target targetParent = resolve(targetParentDocumentId);
        if (!source.rootId.equals(targetParent.rootId)) throw new FileNotFoundException("Cannot copy across roots");
        if (!targetParent.file.isDirectory()) throw new FileNotFoundException("Target is not a directory");
        if (source.file.isDirectory() && isSameOrDescendant(source.file, targetParent.file)) {
            throw new FileNotFoundException("Cannot copy a folder into itself");
        }
        String name = uniqueCopyName(targetParent.file, source.file.getName());
        File dest = new File(targetParent.file, name);
        if (!isSafeFile(targetParent.baseDir, dest)) throw new FileNotFoundException("Invalid target path");
        try {
            copyRecursive(source.file, dest, source.baseDir);
        } catch (IOException e) {
            FileUtilsX.deleteRecursively(dest);
            throw new FileNotFoundException("Copy failed: " + e.getMessage());
        }
        String newId = targetParent.rootId + ":" + joinRel(targetParent.relPath, name);
        notifyChanged(targetParentDocumentId);
        return newId;
    }

    private static String uniqueCopyName(File dir, String original) {
        String name = original;
        int counter = 1;
        while (new File(dir, name).exists() || FileUtilsX.isSymlink(new File(dir, name))) {
            String base = original;
            String ext = "";
            int dot = original.lastIndexOf('.');
            if (dot > 0) {
                base = original.substring(0, dot);
                ext = original.substring(dot);
            }
            name = base + " (" + counter + ")" + ext;
            counter++;
        }
        return name;
    }

    private static void copyRecursive(File src, File dst, File baseDir) throws IOException {
        if (!isSafeFile(baseDir, src)) throw new IOException("Unsafe source");
        if (FileUtilsX.isSymlink(src)) {
            String linkTarget = Files.readSymbolicLink(src.toPath()).toString();
            try {
                Files.createSymbolicLink(dst.toPath(), java.nio.file.Paths.get(linkTarget));
            } catch (Throwable t) {
                throw new IOException("Could not copy symlink");
            }
            return;
        }
        if (src.isDirectory()) {
            if (!dst.mkdirs() && !dst.isDirectory()) throw new IOException("Could not create folder");
            File[] children = src.listFiles();
            if (children != null) {
                for (File child : children) {
                    if (!isSafeFile(baseDir, child)) continue;
                    copyRecursive(child, new File(dst, child.getName()), baseDir);
                }
            }
        } else {
            File parent = dst.getParentFile();
            if (parent != null) FileUtilsX.mkdirs(parent);
            FileUtilsX.copyFile(src, dst);
            FileUtilsX.chmod(dst, 0644);
        }
    }

    @Override
    public boolean isChildDocument(String parentDocumentId, String documentId) {
        try {
            Target parent = resolve(parentDocumentId);
            Target child = resolve(documentId);
            if (!parent.rootId.equals(child.rootId)) return false;
            if (parent.relPath.isEmpty()) return !child.relPath.isEmpty();
            return child.relPath.startsWith(parent.relPath + "/");
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public String getDocumentType(String documentId) throws FileNotFoundException {
        return mimeType(resolve(documentId).file);
    }

    private void notifyChanged(String documentId) {
        try {
            Uri uri = DocumentsContract.buildDocumentUri(authority(), documentId);
            getContext().getContentResolver().notifyChange(uri, null);
        } catch (Throwable ignored) {
        }
    }
}

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;

// Tracks workspace paths, staged entries, and reusable file hashes.
public final class Index {
    private static final long CACHE_MARGIN = 50_000_000L;

    private final Path root;
    private final HashMap<IndexEntry> entries = new HashMap<>();
    private final HashMap<IndexEntry> staged = new HashMap<>();
    private long savedAtNanos = Long.MIN_VALUE;

    public Index(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    public void setSavedAtNanos(long savedAtNanos) {
        this.savedAtNanos = savedAtNanos;
    }

    public IndexEntry get(String path) {
        return entries.get(path);
    }

    public void put(IndexEntry entry) {
        entries.put(entry.path, entry);  // all tracked files
        if (entry.stagedId != null || entry.stagedDelete) staged.put(entry.path, entry);  // marked
        else staged.remove(entry.path);
    }

    public IndexEntry remove(String path) {
        staged.remove(path);
        return entries.remove(path);
    }

    public String[] paths() {
        return entries.keys();
    }

    public String[] stagedPaths() {
        return staged.keys();
    }

    public int stagedCount() {
        return staged.size();
    }

    public void stage(IndexEntry entry, String blobId) {
        boolean same = blobId == null ? entry.headId == null : blobId.equals(entry.headId);
        entry.stagedId = same ? null : blobId;
        entry.stagedDelete = !same && blobId == null;
        put(entry);
    }

    public void unstage(IndexEntry entry) {
        entry.stagedId = null;
        entry.stagedDelete = false;
        put(entry);
    }

    public String hashOf(Path file, IndexEntry entry) {
        Path path = visiblePath(file);
        if (path == null) throw new VcsException("not a regular file: " + file);
        try {
            BasicFileAttributes before = attributes(path);
            long mtime = nanos(before.lastModifiedTime().toInstant());  // used to skip unchanged files
            if (entry != null && entry.cachedId != null && entry.cachedSize == before.size()
                    && entry.cachedMtime == mtime && savedAtNanos >= Long.MIN_VALUE + CACHE_MARGIN
                    && mtime < savedAtNanos - CACHE_MARGIN) return entry.cachedId;

            byte[] bytes = readTextFile(path, file);  // otherwise read the file
            String id = ObjectStore.hash("blob", bytes, 0, bytes.length);
            if (entry != null) {
                BasicFileAttributes after = attributes(path);
                // Avoid caching a read that overlapped a change in file metadata.
                entry.cachedId = null;
                if (bytes.length == before.size() && before.size() == after.size()
                        && before.lastModifiedTime().equals(after.lastModifiedTime())) {
                    entry.cachedId = id;
                    entry.cachedSize = before.size();
                    entry.cachedMtime = mtime;
                }
            }
            return id;
        } catch (IOException e) {
            throw unreadable(file, e);
        }
    }

    public byte[] readText(Path file) {
        Path path = visiblePath(file);
        if (path == null) throw new VcsException("not a regular file: " + file);
        try {
            attributes(path);
            return readTextFile(path, file);
        } catch (IOException e) {
            throw unreadable(file, e);
        }
    }

    public String[] scan() {
        return scan(".");
    }

    public String[] scan(String path) {
        Path start = visiblePath(Path.of(path));
        DynamicArray<String> files = new DynamicArray<>();
        if (start != null) scan(start, files);
        String[] result = new String[files.size()];
        for (int i = 0; i < result.length; i++) result[i] = files.get(i);
        Sorter.sort(result);  // stable output order
        return result;
    }

    private void scan(Path path, DynamicArray<String> files) {
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            StringBuilder relative = new StringBuilder();
            for (Path name : root.relativize(path)) {
                if (relative.length() > 0) relative.append('/');
                relative.append(name);
            }
            files.add(relative.toString());
        } else if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            File[] children = path.toFile().listFiles();
            if (children == null) throw new VcsException("cannot list directory " + path);
            for (File child : children) {
                if (!child.getName().equals(".mvcs")) scan(child.toPath(), files);
            }
        }
    }

    Path visiblePath(Path file) {
        for (Path name : file) {
            if (name.toString().equals("..")) throw new VcsException("invalid workspace path: " + file);
        }
        Path path = root.resolve(file).normalize();
        if (!path.startsWith(root)) throw new VcsException("invalid workspace path: " + file);
        Path current = root;
        for (Path name : root.relativize(path)) {
            current = current.resolve(name);
            if (name.toString().equals(".mvcs") || Files.isSymbolicLink(current)) return null;
        }
        return path;
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        BasicFileAttributes result = Files.readAttributes(path, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!result.isRegularFile()) throw new VcsException("not a regular file: " + path);
        return result;
    }

    private static byte[] readTextFile(Path path, Path display) throws IOException {
        byte[] bytes;
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readAllBytes();
        }
        for (byte b : bytes) {
            if (b == 0) throw new NonTextFile(display);
        }
        try {
            Text.decode(bytes, 0, bytes.length, "invalid UTF-8");
        } catch (VcsException e) {
            throw new NonTextFile(display);
        }
        return bytes;
    }

    static final class NonTextFile extends VcsException {
        NonTextFile(Path path) {
            super("not a text file: " + path);
        }
    }

    private static long nanos(Instant time) {
        long second = time.getEpochSecond();
        try {
            if (second < 0) {
                return Math.subtractExact(Math.multiplyExact(second + 1, 1_000_000_000L),
                        1_000_000_000L - time.getNano());
            }
            return Math.addExact(Math.multiplyExact(second, 1_000_000_000L), time.getNano());
        } catch (ArithmeticException e) {
            return second < 0 ? Long.MIN_VALUE : Long.MAX_VALUE;
        }
    }

    private static VcsException unreadable(Path path, IOException error) {
        return new VcsException("cannot read " + path + ": " + error.getMessage());
    }
}

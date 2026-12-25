import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

// Reports sorted staging and workspace changes relative to the index.
public final class Status {
    public enum Kind { NEW, MODIFIED, DELETED }

    public static final class Staged {
        public final String path;
        public final Kind kind;

        Staged(String path, Kind kind) {
            this.path = path;
            this.kind = kind;
        }
    }

    public final Staged[] staged;
    public final String[] modified;
    public final String[] deleted;
    public final String[] untracked;

    private Status(Staged[] staged, String[] modified, String[] deleted, String[] untracked) {
        this.staged = staged;
        this.modified = modified;
        this.deleted = deleted;
        this.untracked = untracked;
    }

    static Status inspect(Index index, DynamicArray<Operation.IndexChange> caches) {
        String[] stagedPaths = index.stagedPaths();
        Sorter.sort(stagedPaths);
        Staged[] staged = new Staged[stagedPaths.length];
        for (int i = 0; i < staged.length; i++) {
            IndexEntry entry = index.get(stagedPaths[i]);
            Kind kind = entry.stagedDelete ? Kind.DELETED : entry.headId == null ? Kind.NEW : Kind.MODIFIED;
            staged[i] = new Staged(entry.path, kind);
        }

        DynamicArray<String> modified = new DynamicArray<>();
        DynamicArray<String> deleted = new DynamicArray<>();
        DynamicArray<String> untracked = new DynamicArray<>();
        HashMap<Boolean> present = new HashMap<>();
        for (String path : index.scan()) {
            IndexEntry entry = index.get(path);
            if (entry == null || entry.stagedDelete) untracked.add(path);
            else {
                present.put(path, true);
                IndexEntry copy = entry.copy();
                String id = index.hashOf(Path.of(path), copy);
                String marked = entry.stagedId == null ? entry.headId : entry.stagedId;
                if (!id.equals(marked)) modified.add(path);
                if (!sameCache(entry, copy)) caches.add(new Operation.IndexChange(path, entry, copy));
            }
        }

        String[] paths = index.paths();
        Sorter.sort(paths);
        for (String path : paths) {
            if (!index.get(path).stagedDelete && !present.containsKey(path)) deleted.add(path);
        }
        return new Status(staged, array(modified), array(deleted), array(untracked));
    }

    static void requireClean(Index index) {
        if (index.stagedCount() != 0) throw new VcsException("staged changes in the workspace");
        for (String path : index.paths()) {
            IndexEntry entry = index.get(path);
            Path file = index.visiblePath(Path.of(path));
            if (file == null || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !entry.headId.equals(index.hashOf(file, entry.copy()))) {
                throw new VcsException("tracked file has local changes: " + path);
            }
        }
    }

    private static boolean sameCache(IndexEntry a, IndexEntry b) {
        return Operation.same(a.cachedId, b.cachedId) && a.cachedSize == b.cachedSize && a.cachedMtime == b.cachedMtime;
    }

    private static String[] array(DynamicArray<String> paths) {
        String[] result = new String[paths.size()];
        for (int i = 0; i < result.length; i++) result[i] = paths.get(i);
        return result;
    }
}

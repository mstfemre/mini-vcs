import java.nio.charset.StandardCharsets;

// Supplies the user's choices for conflicting text chunks and delete/modify edits.
public interface ConflictResolver {
    String[] resolveLines(String path, MergeChunk chunk);
    int resolveDelete(String path, boolean oursDeleted);
}

// Plans a merge relative to our tree without writing objects or workspace files to disk.
final class MergePlan {
    private final ObjectStore store;
    private final ConflictResolver resolver;

    MergePlan(ObjectStore store, ConflictResolver resolver) {
        this.store = store;
        this.resolver = resolver;
    }

    DynamicArray<FileChange> changes(String base, String ours, String theirs) {
        DynamicArray<FileChange> ourChanges = TreeDiff.diff(store, base, ours);
        DynamicArray<FileChange> theirChanges = TreeDiff.diff(store, base, theirs);
        HashMap<FileChange> byPath = byPath(ourChanges);
        checkCollisions(theirChanges, byPath);
        checkCollisions(ourChanges, byPath(theirChanges));
        DynamicArray<FileChange> result = new DynamicArray<>();
        for (int i = 0; i < theirChanges.size(); i++) {
            FileChange incoming = theirChanges.get(i);
            FileChange local = byPath.get(incoming.path);
            if (local == null) result.add(incoming);  // only they changed the file
            else if (!Operation.same(local.newId, incoming.newId)) {  // both changed it
                String resolved = resolve(local, incoming.newId);
                if (!Operation.same(local.newId, resolved)) {
                    result.add(new FileChange(local.path, local.newId, resolved));
                }
            }
        }
        return result;
    }

    private static HashMap<FileChange> byPath(DynamicArray<FileChange> changes) {
        HashMap<FileChange> result = new HashMap<>();
        for (int i = 0; i < changes.size(); i++) {
            FileChange change = changes.get(i);
            result.put(change.path, change);
        }
        return result;
    }

    // Two branches cannot supply a file and a descendant of that file.
    private static void checkCollisions(DynamicArray<FileChange> changes, HashMap<FileChange> other) {
        for (int i = 0; i < changes.size(); i++) {
            FileChange change = changes.get(i);
            if (change.newId == null) continue;
            for (int slash = change.path.indexOf('/'); slash >= 0; slash = change.path.indexOf('/', slash + 1)) {
                FileChange parent = other.get(change.path.substring(0, slash));
                if (parent != null && parent.newId != null) {
                    throw new VcsException("file/directory collision at " + parent.path);
                }
            }
        }
    }

    private String resolve(FileChange ours, String theirs) {
        if (ours.newId == null || theirs == null) {  // one side deleted the file
            if (resolver == null) throw new VcsException("merge conflict at " + ours.path);
            int choice = resolver.resolveDelete(ours.path, ours.newId == null);
            if (choice == 1) return ours.newId;
            if (choice == 2) return theirs;
            throw new VcsException("invalid conflict choice for " + ours.path);
        }
        DynamicArray<MergeChunk> chunks = Merge3.merge(lines(ours.oldId), lines(ours.newId), lines(theirs));
        StringBuilder merged = new StringBuilder();
        for (int i = 0; i < chunks.size(); i++) {
            MergeChunk chunk = chunks.get(i);
            String[] selected = chunk.merged;
            if (chunk.conflict) {  // ask the user
                if (resolver == null) throw new VcsException("merge conflict at " + ours.path);
                selected = resolver.resolveLines(ours.path, chunk);
                if (selected == null) throw new VcsException("merge aborted at " + ours.path);
            }
            for (String line : selected) {
                if (line == null || line.indexOf(0) >= 0) {
                    throw new VcsException("not a text file: " + ours.path);
                }
                merged.append(line);
            }
        }
        byte[] bytes = merged.toString().getBytes(StandardCharsets.UTF_8);
        return store.put("blob", bytes);
    }

    private String[] lines(String id) {
        if (id == null) return new String[0];
        StoredObject blob = store.get(id);
        if (!blob.type.equals("blob")) throw new VcsException("expected a blob: " + id);
        return Lines.split(blob.buf, blob.off, blob.len);
    }
}

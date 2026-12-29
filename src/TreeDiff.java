// Compares sorted directory entries while skipping shared subtrees.
public final class TreeDiff {
    private TreeDiff() {
    }

    public static DynamicArray<FileChange> diff(ObjectStore store, String oldRoot, String newRoot) {
        DynamicArray<FileChange> changes = new DynamicArray<>();
        compare(store, oldRoot, newRoot, "", changes);
        return changes;
    }

    private static void compare(ObjectStore store, String oldId, String newId, String prefix,
            DynamicArray<FileChange> changes) {
        if (oldId == null ? newId == null : oldId.equals(newId)) return;  // same ID: skip it
        TreeEntry[] oldEntries = Trees.read(store, oldId);
        TreeEntry[] newEntries = Trees.read(store, newId);
        int i = 0;
        int j = 0;
        while (i < oldEntries.length || j < newEntries.length) {  // walk both sorted lists
            TreeEntry before = i < oldEntries.length ? oldEntries[i] : null;
            TreeEntry after = j < newEntries.length ? newEntries[j] : null;
            int order = before == null ? 1 : after == null ? -1 : before.name.compareTo(after.name);
            if (order <= 0) i++;  // name is only in the old tree, or in both
            else before = null;
            if (order >= 0) j++;  // name is only in the new tree, or in both
            else after = null;

            String path = prefix + (before != null ? before.name : after.name);
            String oldBlob = before != null && !before.isTree() ? before.id : null;
            String newBlob = after != null && !after.isTree() ? after.id : null;
            if (oldBlob == null ? newBlob != null : !oldBlob.equals(newBlob)) {  // file changed
                changes.add(new FileChange(path, oldBlob, newBlob));
            }
            String oldTree = before != null && before.isTree() ? before.id : null;
            String newTree = after != null && after.isTree() ? after.id : null;
            if (oldTree != null || newTree != null) compare(store, oldTree, newTree, path + "/", changes);
        }
    }
}

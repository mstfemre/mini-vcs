import java.nio.charset.StandardCharsets;

// Reads directory objects and applies batches of path changes to a Merkle tree.
public final class Trees {
    private Trees() {
    }

    public static TreeEntry[] parse(StoredObject object) {
        if (!object.type.equals("tree")) throw new VcsException("expected a tree object");
        String text = Text.decode(object.buf, object.off, object.len, "invalid tree object");
        DynamicArray<TreeEntry> entries = new DynamicArray<>();
        String previous = null;
        int start = 0;
        while (start < text.length()) {
            int end = text.indexOf('\n', start);
            int nameStart = start + 70;
            if (end <= nameStart || text.charAt(start + 4) != ' ' || text.charAt(nameStart - 1) != ' ') {
                throw new VcsException("invalid tree object");
            }
            String type = text.substring(start, start + 4);
            String id = text.substring(start + 5, nameStart - 1);
            String field = text.substring(nameStart, end);
            String name = Text.unescape(field);
            TreeEntry entry = new TreeEntry(type, id, name);
            validate(entry);
            if (!Text.escape(name).equals(field) || previous != null && previous.compareTo(name) >= 0) {
                throw new VcsException("invalid tree object");
            }
            entries.add(entry);
            previous = name;
            start = end + 1;
        }
        TreeEntry[] result = new TreeEntry[entries.size()];
        for (int i = 0; i < result.length; i++) result[i] = entries.get(i);
        return result;
    }

    public static byte[] serialize(TreeEntry[] entries) {
        HashMap<TreeEntry> byName = new HashMap<>();
        for (TreeEntry entry : entries) {
            validate(entry);
            if (byName.containsKey(entry.name)) throw new VcsException("duplicate tree entry " + entry.name);
            byName.put(entry.name, entry);
        }
        return serialize(byName);
    }

    private static byte[] serialize(HashMap<TreeEntry> entries) {
        String[] names = entries.keys();
        Sorter.sort(names);  // fixed order, so equal folders get equal IDs
        StringBuilder text = new StringBuilder();
        for (String name : names) {
            TreeEntry entry = entries.get(name);
            text.append(entry.type).append(' ').append(entry.id).append(' ')
                    .append(Text.escape(name)).append('\n');
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static TreeEntry[] read(ObjectStore store, String id) {
        return id == null ? new TreeEntry[0] : parse(store.get(id));
    }

    public static TreeEntry find(ObjectStore store, String rootId, String path) {
        String[] names = pathParts(path);
        String id = rootId;
        for (int i = 0; i < names.length; i++) {
            TreeEntry entry = findEntry(read(store, id), names[i]);
            if (entry == null || i == names.length - 1) return entry;
            if (!entry.isTree()) return null;
            id = entry.id;
        }
        return null;
    }

    private static TreeEntry findEntry(TreeEntry[] entries, String name) {
        int low = 0;
        int high = entries.length - 1;
        while (low <= high) {
            int middle = low + (high - low) / 2;
            TreeEntry entry = entries[middle];
            int order = entry.name.compareTo(name);  // binary search in the sorted entries
            if (order == 0) return entry;
            if (order < 0) low = middle + 1;
            else high = middle - 1;
        }
        return null;
    }

    // Group edits by directory so each affected tree is processed once.
    public static String rebuild(ObjectStore store, String rootId, DynamicArray<FileChange> changes) {
        Edit root = new Edit();
        for (int i = 0; i < changes.size(); i++) {
            FileChange change = changes.get(i);
            if (change.newId != null && !ObjectStore.isId(change.newId)) {
                throw new VcsException("invalid blob ID for " + change.path);
            }
            Edit edit = root;
            for (String name : pathParts(change.path)) {
                Edit child = edit.children.get(name);
                if (child == null) {  // one node for each folder on the path
                    child = new Edit();
                    edit.children.put(name, child);
                }
                edit = child;
            }
            edit.fileChanged = true;
            edit.blobId = change.newId;
        }
        String id = rewrite(store, rootId, root, "");  // rewrite only the changed folders
        return id == null ? store.put("tree", new byte[0]) : id;
    }

    private static String rewrite(ObjectStore store, String id, Edit edits, String prefix) {
        if (edits.children.size() == 0) return id;  // nothing changed below: keep the old ID
        HashMap<TreeEntry> entries = new HashMap<>();
        for (TreeEntry entry : read(store, id)) entries.put(entry.name, entry);
        boolean changed = false;
        for (String name : edits.children.keys()) {  // visit only the edited names
            TreeEntry before = entries.get(name);
            TreeEntry after = rewriteEntry(store, before, edits.children.get(name), name, prefix);
            if (before != after) {
                changed = true;
                if (after == null) entries.remove(name);  // the file was deleted
                else entries.put(name, after);
            }
        }
        if (!changed) return id;  // same content: reuse the old tree
        return entries.size() == 0 ? null : store.put("tree", serialize(entries));
    }

    private static TreeEntry rewriteEntry(ObjectStore store, TreeEntry before, Edit edit, String name,
            String prefix) {
        String oldTree = before != null && before.isTree() ? before.id : null;
        String oldBlob = before != null && !before.isTree() ? before.id : null;
        String blob = edit.fileChanged ? edit.blobId : oldBlob;
        String tree = rewrite(store, oldTree, edit, prefix + name + "/");  // go into subfolder
        if (blob != null && tree != null) throw new VcsException("file/directory collision at " + prefix + name);
        if (tree != null) return tree.equals(oldTree) ? before : new TreeEntry("tree", tree, name);
        if (blob != null) return blob.equals(oldBlob) ? before : new TreeEntry("blob", blob, name);
        return null;
    }

    static String[] pathParts(String path) {
        if (path == null) throw new VcsException("invalid path");
        DynamicArray<String> names = new DynamicArray<>();
        int start = 0;
        for (int i = 0; i <= path.length(); i++) {
            if (i != path.length() && path.charAt(i) != '/') continue;
            String name = path.substring(start, i);
            if (!validName(name)) throw new VcsException("invalid path " + path);
            names.add(name);
            start = i + 1;
        }
        String[] result = new String[names.size()];
        for (int i = 0; i < result.length; i++) result[i] = names.get(i);
        return result;
    }

    private static boolean validName(String name) {
        return !name.isEmpty() && !name.equals(".") && !name.equals("..")
                && name.indexOf('/') < 0 && name.indexOf('\0') < 0;
    }

    private static void validate(TreeEntry entry) {
        if ((!entry.isTree() && !entry.type.equals("blob")) || !ObjectStore.isId(entry.id)
                || !validName(entry.name)) throw new VcsException("invalid tree entry " + entry.name);
    }

    // Holds edits at a path and below it.
    private static final class Edit {
        final HashMap<Edit> children = new HashMap<>();
        boolean fileChanged;
        String blobId;
    }
}

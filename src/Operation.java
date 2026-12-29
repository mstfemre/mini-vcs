// Describes the reversible changes made by one repository command.
public final class Operation {
    public final String description;
    public final String oldHead;
    public final String newHead;
    final DynamicArray<BranchChange> branches = new DynamicArray<>();
    final DynamicArray<IndexChange> entries = new DynamicArray<>();
    final DynamicArray<FileChange> files = new DynamicArray<>();

    Operation(String description, String oldHead, String newHead) {
        this.description = description;
        this.oldHead = oldHead;
        this.newHead = newHead;
    }

    boolean isEmpty() {
        return oldHead.equals(newHead) && branches.size() == 0 && entries.size() == 0 && files.size() == 0;
    }

    void update(StateFile state, boolean forward) {
        state.head = forward ? newHead : oldHead;  // new value for redo, old for undo
        for (int i = 0; i < branches.size(); i++) {
            BranchChange change = branches.get(i);
            String id = forward ? change.newId : change.oldId;
            if (id == null) state.branches.remove(change.name);  // the branch did not exist
            else state.branches.put(change.name, id);  // point the branch to this commit
        }
        for (int i = 0; i < entries.size(); i++) {
            IndexChange change = entries.get(i);
            IndexEntry entry = forward ? change.after : change.before;
            if (entry == null) state.index.remove(change.path);  // the file had no record
            else state.index.put(entry.copy());  // restore the file record
        }
    }

    DynamicArray<FileChange> workingChanges(boolean forward) {
        if (forward) return files;
        DynamicArray<FileChange> reversed = new DynamicArray<>();
        for (int i = 0; i < files.size(); i++) {
            FileChange change = files.get(i);
            reversed.add(new FileChange(change.path, change.newId, change.oldId));  // swap for undo
        }
        return reversed;
    }

    static boolean same(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    static final class BranchChange {
        final String name;
        final String oldId;
        final String newId;

        BranchChange(String name, String oldId, String newId) {
            this.name = name;
            this.oldId = oldId;
            this.newId = newId;
        }
    }

    static final class IndexChange {
        final String path;
        final IndexEntry before;
        final IndexEntry after;

        IndexChange(String path, IndexEntry before, IndexEntry after) {
            this.path = path;
            this.before = before;
            this.after = after;
        }
    }
}

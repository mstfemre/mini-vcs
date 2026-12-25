import java.io.PrintStream;
import java.nio.file.Path;

// Prints line-numbered changes between snapshots or between a snapshot and the workspace.
final class DiffPrinter {
    private final ObjectStore store;
    private final String[] filters;
    private final PrintStream out;
    private boolean printed;
    private long added;
    private long removed;
    private long unchanged;

    private DiffPrinter(ObjectStore store, String[] filters, PrintStream out) {
        this.store = store;
        this.filters = filters;
        this.out = out;
    }

    static void print(Repository repo, Commit before, Commit after, boolean working, String[] filters, PrintStream out) {
        DiffPrinter diff = new DiffPrinter(repo.objects(), filters, out);
        if (working) diff.working(repo, before);
        else diff.committed(before, after);
        if (!diff.printed) out.println("No differences.");
        else out.println(diff.added + " added, " + diff.removed + " removed, " + diff.unchanged + " unchanged");
    }

    private void committed(Commit before, Commit after) {
        DynamicArray<FileChange> changes = TreeDiff.diff(store, FileVersions.tree(before), FileVersions.tree(after));
        for (int i = 0; i < changes.size(); i++) {
            FileChange change = changes.get(i);
            if (selected(change.path)) file(change.path, change.oldId, FileVersions.lines(store, change.newId));
        }
    }

    private void working(Repository repo, Commit before) {
        HashMap<String> oldIds = new HashMap<>();
        HashMap<Boolean> present = new HashMap<>();
        DynamicArray<FileChange> oldFiles = TreeDiff.diff(store, FileVersions.tree(before), null);
        for (int i = 0; i < oldFiles.size(); i++) {
            FileChange file = oldFiles.get(i);
            if (selected(file.path)) oldIds.put(file.path, file.oldId);
        }
        Index index = new Index(repo.root());
        for (String path : index.scan()) {
            if (selected(path) && (repo.entry(path) != null || oldIds.containsKey(path))) present.put(path, true);
        }
        HashMap<Boolean> paths = new HashMap<>();
        for (String path : oldIds.keys()) paths.put(path, true);
        for (String path : present.keys()) paths.put(path, true);
        String[] sorted = paths.keys();
        Sorter.sort(sorted);
        for (String path : sorted) {
            String oldId = oldIds.get(path);
            if (!present.containsKey(path)) {
                file(path, oldId, new String[0]);
                continue;
            }
            byte[] bytes = index.readText(Path.of(path));
            if (!ObjectStore.hash("blob", bytes, 0, bytes.length).equals(oldId)) {
                file(path, oldId, Lines.split(bytes, 0, bytes.length));
            }
        }
    }

    private boolean selected(String path) {
        if (filters.length == 0) return true;
        for (String filter : filters) {
            if (filter.equals(".") || path.equals(filter) || path.startsWith(filter + "/")) return true;
        }
        return false;
    }

    private void file(String path, String oldId, String[] after) {
        printed = true;
        out.println("diff " + path);
        DynamicArray<DiffLine> lines = Diff.script(FileVersions.lines(store, oldId), after);
        for (int i = 0; i < lines.size(); i++) {
            DiffLine line = lines.get(i);
            if (line.type == '+') added++;
            else if (line.type == '-') removed++;
            else unchanged++;
            String oldNo = line.oldNo == 0 ? "-" : Integer.toString(line.oldNo);
            String newNo = line.newNo == 0 ? "-" : Integer.toString(line.newNo);
            out.print(oldNo + " " + newNo + " " + line.type + " " + line.text);
            if (!line.text.endsWith("\n")) {
                out.println();
                out.println("\\ No newline at end of file");
            }
        }
    }
}

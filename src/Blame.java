import java.io.PrintStream;

// Traces each requested line back to a commit that introduced it.
final class Blame {
    private final ObjectStore store;
    private final String path;
    private final Commit[] origins;
    private final HashMap<LineList> waiting = new HashMap<>();
    private final MaxHeap<Commit> pending = new MaxHeap<>(new CommitOrder());

    private Blame(ObjectStore store, String path, int count) {
        this.store = store;
        this.path = path;
        origins = new Commit[count];
    }

    static void print(Repository repo, String path, String version, PrintStream out) {
        if (path.equals(".")) throw new VcsException("expected a file path for blame");
        Commit commit = version == null ? repo.headCommit() : repo.resolve(version);
        ObjectStore store = repo.objects();
        String id = FileVersions.blob(store, commit, path);
        if (id == null) throw new VcsException("file not found in " + (version == null ? "HEAD" : version) + ": " + path);
        String[] lines = FileVersions.lines(store, id);
        Blame blame = new Blame(store, path, lines.length);
        blame.trace(commit);
        for (int i = 0; i < lines.length; i++) {
            Commit origin = blame.origins[i];
            out.print(FileVersions.shortId(origin) + " (" + origin.author + " " + (i + 1) + ") " + lines[i]);
            if (!lines[i].endsWith("\n")) out.println();
        }
    }

    private void trace(Commit start) {
        if (origins.length == 0) return;
        LineList first = queue(start);
        for (int i = 0; i < origins.length; i++) first.add(new Line(i));  // start with every line
        while (!pending.isEmpty()) {
            Commit commit = pending.poll();  // children come before parents
            pass(commit, waiting.remove(commit.id));
        }
    }

    // If a parent has the identical blob, transfer the whole list in constant time.
    private void pass(Commit commit, LineList lines) {
        String blob = FileVersions.blob(store, commit, path);
        String[] parentIds = new String[commit.parents.length];
        for (int i = 0; i < parentIds.length; i++) {
            parentIds[i] = FileVersions.blob(store, commit.parents[i], path);
            if (blob.equals(parentIds[i])) {  // file is the same in this parent
                queue(commit.parents[i]).append(lines);
                return;
            }
        }
        int[][] matches = new int[parentIds.length][];
        if (parentIds.length > 0) {
            String[] current = FileVersions.lines(store, blob);
            for (int i = 0; i < parentIds.length; i++) {  // match lines with each parent
                if (parentIds[i] != null) matches[i] = Diff.match(current, FileVersions.lines(store, parentIds[i]));
            }
        }
        for (Line line = lines.head; line != null;) {
            Line next = line.next;
            passLine(commit, matches, line);
            line = next;
        }
    }

    private void passLine(Commit commit, int[][] matches, Line line) {
        for (int i = 0; i < matches.length; i++) {
            if (matches[i] == null || matches[i][line.position] < 0) continue;  // not in parent
            line.position = matches[i][line.position];
            queue(commit.parents[i]).add(line);  // the line is older: pass it back
            return;
        }
        origins[line.original] = commit;  // no parent has it: added here
    }

    private LineList queue(Commit commit) {
        LineList list = waiting.get(commit.id);
        if (list == null) {
            list = new LineList();
            waiting.put(commit.id, list);
            pending.add(commit);
        }
        return list;
    }

    private static final class Line {
        final int original;
        int position;
        Line next;

        Line(int position) {
            original = position;
            this.position = position;
        }
    }

    private static final class LineList {
        Line head;
        Line tail;

        void add(Line line) {
            line.next = null;
            if (tail == null) head = line;
            else tail.next = line;
            tail = line;
        }

        void append(LineList lines) {
            if (tail == null) head = lines.head;
            else tail.next = lines.head;
            tail = lines.tail;
        }
    }
}

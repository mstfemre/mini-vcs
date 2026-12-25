import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;

// Reads and atomically replaces the repository's state and operation history.
public final class StateFile {
    private static final String HEADER = "MVCS-STATE 1";
    private final Path file;
    final HashMap<String> branches = new HashMap<>();
    final Index index;
    String author = "";
    String head = "main";
    History history = new History(null, null);

    StateFile(Path root) {
        file = root.resolve(".mvcs/state.txt");
        index = new Index(root);
    }

    static StateFile load(Path root) {
        StateFile state = new StateFile(root);
        try {
            new Reader(Files.readAllBytes(state.file)).read(state);
            return state;
        } catch (IOException e) {
            throw new VcsException("cannot read state: " + e.getMessage());
        }
    }

    void save() {
        Instant now = Instant.now();
        long savedAt = now.getEpochSecond() * 1_000_000_000L + now.getNano();
        try {
            Path temp = Files.createTempFile(file.getParent(), "state-", ".tmp");
            boolean moved = false;
            try {
                try (BufferedWriter out = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                    line(out, HEADER);
                    line(out, "savedAt " + savedAt);
                    line(out, "author " + Text.escape(author));
                    line(out, "head " + Text.escape(head));
                    writeRefsAndIndex(out);
                    writeStack(out, "undo", history.undo);
                    writeStack(out, "redo", history.redo);
                }
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                moved = true;
            } finally {
                if (!moved) Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new VcsException("cannot save state: " + e.getMessage());
        }
        index.setSavedAtNanos(savedAt);
    }

    private void writeRefsAndIndex(BufferedWriter out) throws IOException {
        String[] names = branches.keys();
        Sorter.sort(names);
        for (String name : names) line(out, "branch " + Text.escape(name) + " " + Text.escape(branches.get(name)));
        String[] paths = index.paths();
        Sorter.sort(paths);
        for (String path : paths) line(out, "entry " + Text.escape(path) + " " + entry(index.get(path)));
    }

    private static void writeStack(BufferedWriter out, String kind, History.Node stack) throws IOException {
        for (History.Node node = stack; node != null; node = node.next) {
            Operation op = node.operation;
            line(out, kind + " " + Text.escape(op.description) + " " + Text.escape(op.oldHead)
                    + " " + Text.escape(op.newHead));
            for (int i = 0; i < op.branches.size(); i++) {
                Operation.BranchChange c = op.branches.get(i);
                line(out, "branchDelta " + Text.escape(c.name) + " " + field(c.oldId) + " " + field(c.newId));
            }
            for (int i = 0; i < op.entries.size(); i++) {
                Operation.IndexChange c = op.entries.get(i);
                line(out, "indexDelta " + Text.escape(c.path) + " " + entry(c.before) + " " + entry(c.after));
            }
            for (int i = 0; i < op.files.size(); i++) {
                FileChange c = op.files.get(i);
                line(out, "fileDelta " + Text.escape(c.path) + " " + field(c.oldId) + " " + field(c.newId));
            }
            line(out, "end");
        }
    }

    private static String entry(IndexEntry entry) {
        if (entry == null) return "-";
        return "+ " + field(entry.headId) + " " + field(entry.stagedId) + " "
                + (entry.stagedDelete ? "1" : "0") + " " + field(entry.cachedId) + " "
                + entry.cachedSize + " " + entry.cachedMtime;
    }

    private static String field(String value) {
        return value == null ? "-" : Text.escape(value);
    }

    private static void line(BufferedWriter out, String value) throws IOException {
        out.write(value);
        out.write('\n');
    }

    private static final class Reader {
        private final byte[] bytes;
        private int offset;
        private int number;
        private String[] fields;
        private int cursor;

        Reader(byte[] bytes) {
            this.bytes = bytes;
        }

        void read(StateFile state) {
            if (!HEADER.equals(nextLine())) throw invalid();
            readKind("savedAt");
            state.index.setSavedAtNanos(number());
            done();
            readKind("author");
            state.author = escaped();
            done();
            readKind("head");
            int headLine = number;
            state.head = head();
            done();
            History.Node undo = null;
            History.Node redo = null;
            while (nextFields()) {
                switch (take()) {
                    case "branch": readBranch(state); break;
                    case "entry": readEntry(state); break;
                    case "undo": undo = new History.Node(readOperation(), undo); break;
                    case "redo": redo = new History.Node(readOperation(), redo); break;
                    default: throw invalid();
                }
            }
            if (!ObjectStore.isId(state.head) && !state.branches.containsKey(state.head)) {
                number = headLine;
                throw invalid();
            }
            state.history = new History(History.reverse(undo), History.reverse(redo));
        }

        private void readBranch(StateFile state) {
            String name = branchName();
            String id = ref(escaped());
            done();
            if (state.branches.containsKey(name)) throw invalid();
            state.branches.put(name, id);
        }

        private void readEntry(StateFile state) {
            String path = path();
            IndexEntry entry = entry(path);
            done();
            if (entry == null || state.index.get(path) != null) throw invalid();
            state.index.put(entry);
        }

        private Operation readOperation() {
            Operation op = new Operation(escaped(), head(), head());
            done();
            HashMap<Boolean> seen = new HashMap<>();
            while (nextFields()) {
                String kind = take();
                if (kind.equals("end")) {
                    done();
                    if (op.isEmpty()) throw invalid();
                    return op;
                }
                String key;
                switch (kind) {
                    case "branchDelta":
                        key = branchName();
                        String oldRef = nullableRef();
                        String newRef = nullableRef();
                        if (Operation.same(oldRef, newRef)) throw invalid();
                        op.branches.add(new Operation.BranchChange(key, oldRef, newRef));
                        break;
                    case "indexDelta":
                        key = path();
                        IndexEntry before = entry(key);
                        IndexEntry after = entry(key);
                        if (before == null && after == null) throw invalid();
                        op.entries.add(new Operation.IndexChange(key, before, after));
                        break;
                    case "fileDelta":
                        key = path();
                        String oldId = id();
                        String newId = id();
                        if (Operation.same(oldId, newId)) throw invalid();
                        op.files.add(new FileChange(key, oldId, newId));
                        break;
                    default: throw invalid();
                }
                done();
                String unique = kind + " " + key;
                if (seen.containsKey(unique)) throw invalid();
                seen.put(unique, true);
            }
            throw invalid();
        }

        private IndexEntry entry(String path) {
            String marker = take();
            if (marker.equals("-")) return null;
            if (!marker.equals("+")) throw invalid();
            IndexEntry entry = new IndexEntry(path);
            entry.headId = id();
            entry.stagedId = id();
            String deletion = take();
            if (!deletion.equals("0") && !deletion.equals("1")) throw invalid();
            entry.stagedDelete = deletion.equals("1");
            entry.cachedId = id();
            entry.cachedSize = number();
            entry.cachedMtime = number();
            if (entry.cachedSize < 0 || entry.stagedDelete && (entry.headId == null || entry.stagedId != null)
                    || entry.headId == null && entry.stagedId == null
                    || entry.stagedId != null && entry.stagedId.equals(entry.headId)) throw invalid();
            return entry;
        }

        private String head() {
            String head = escaped();
            if (!ObjectStore.isId(head) && !Repository.validBranchName(head)) throw invalid();
            return head;
        }

        private String branchName() {
            String name = escaped();
            if (!Repository.validBranchName(name)) throw invalid();
            return name;
        }

        private String path() {
            String path = escaped();
            try {
                Workspace.validatePath(path);
                return path;
            } catch (VcsException e) {
                throw invalid();
            }
        }

        private String id() {
            String value = take();
            if (value.equals("-")) return null;
            if (!ObjectStore.isId(value)) throw invalid();
            return value;
        }

        private String nullableRef() {
            String value = take();
            return value.equals("-") ? null : ref(unescape(value));
        }

        private String ref(String value) {
            if (!value.isEmpty() && !ObjectStore.isId(value)) throw invalid();
            return value;
        }

        private long number() {
            try {
                return Long.parseLong(take());
            } catch (NumberFormatException e) {
                throw invalid();
            }
        }

        private String escaped() {
            return unescape(take());
        }

        private String unescape(String value) {
            try {
                return Text.unescape(value);
            } catch (VcsException e) {
                throw invalid();
            }
        }

        private void readKind(String kind) {
            if (!nextFields() || !take().equals(kind)) throw invalid();
        }

        private String take() {
            if (cursor == fields.length) throw invalid();
            return fields[cursor++];
        }

        private void done() {
            if (cursor != fields.length) throw invalid();
        }

        private boolean nextFields() {
            String line = nextLine();
            if (line == null) return false;
            DynamicArray<String> tokens = new DynamicArray<>();
            int start = 0;
            for (int i = 0; i <= line.length(); i++) {
                if (i == line.length() || line.charAt(i) == ' ' || line.charAt(i) == '\t') {
                    if (start < i) tokens.add(line.substring(start, i));
                    start = i + 1;
                } else if (Character.isWhitespace(line.charAt(i)) || Character.isSpaceChar(line.charAt(i))
                        || line.charAt(i) == 0) {
                    throw invalid();
                }
            }
            fields = new String[tokens.size()];
            for (int i = 0; i < fields.length; i++) fields[i] = tokens.get(i);
            cursor = 0;
            return true;
        }

        private String nextLine() {
            number++;
            if (offset == bytes.length) return null;
            int start = offset;
            while (offset < bytes.length && bytes[offset] != '\n') offset++;
            int end = offset;
            if (offset < bytes.length) offset++;
            if (end > start && bytes[end - 1] == '\r') end--;
            return Text.decode(bytes, start, end - start, errorMessage());
        }

        private VcsException invalid() {
            return new VcsException(errorMessage());
        }

        private String errorMessage() {
            return "malformed state at line " + number;
        }
    }
}

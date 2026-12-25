import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;

// Coordinates repository commands with the index, commit graph, workspace, and durable history.
public final class Repository {
    private final Path root;
    private final StateFile state;
    private final ObjectStore store;
    private final CommitGraph graph;
    private final Workspace workspace;

    private Repository(Path root, StateFile state) {
        this.root = root;
        this.state = state;
        store = new ObjectStore(root.resolve(".mvcs/objects.txt"));
        graph = new CommitGraph(store);
        workspace = new Workspace(root, store);
    }

    public static Repository init(Path directory) {
        Path root = realPath(directory);
        Path metadata = root.resolve(".mvcs");
        Path objects = metadata.resolve("objects.txt");
        boolean madeDirectory = false;
        boolean madeObjects = false;
        try {
            Files.createDirectory(metadata);
            madeDirectory = true;
            Files.createFile(objects);
            madeObjects = true;
            StateFile state = new StateFile(root);
            state.branches.put("main", "");
            Repository repo = new Repository(root, state);
            repo.save();
            return repo;
        } catch (IOException | RuntimeException failure) {
            try {
                if (madeObjects) Files.delete(objects);
                if (madeDirectory) Files.delete(metadata);
            } catch (IOException cleanup) {
                throw new VcsException("cannot clean up initialization: " + cleanup.getMessage());
            }
            if (failure instanceof RuntimeException runtime) throw runtime;
            throw new VcsException("cannot initialize repository: " + failure.getMessage());
        }
    }

    public static Repository open(Path directory) {
        for (Path root = realPath(directory); root != null; root = root.getParent()) {
            Path metadata = root.resolve(".mvcs");
            if (Files.notExists(metadata, LinkOption.NOFOLLOW_LINKS)) continue;
            if (!Files.isDirectory(metadata, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(metadata.resolve("objects.txt"), LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(metadata.resolve("state.txt"), LinkOption.NOFOLLOW_LINKS)) {
                throw new VcsException("invalid repository metadata at " + metadata);
            }
            Repository repo = new Repository(root, StateFile.load(root));
            repo.headCommit();
            for (String name : repo.branches()) repo.refCommit(repo.branchId(name));
            return repo;
        }
        throw new VcsException("no repository found");
    }

    private static Path realPath(Path dir) {
        if (dir == null) throw new VcsException("missing repository directory");
        try {
            Path real = dir.toRealPath();
            if (!Files.isDirectory(real)) throw new VcsException("not a directory: " + dir);
            return real;
        } catch (IOException e) {
            throw new VcsException("cannot open directory: " + e.getMessage());
        }
    }

    public Path root() { return root; }
    public String head() { return state.head; }
    public String author() { return state.author; }
    public History history() { return state.history; }
    public ObjectStore objects() { return store; }

    public IndexEntry entry(String path) {
        IndexEntry entry = state.index.get(path);
        return entry == null ? null : entry.copy();
    }

    public String[] indexedPaths() {
        String[] paths = state.index.paths();
        Sorter.sort(paths);
        return paths;
    }

    public int stagedCount() { return state.index.stagedCount(); }

    public String[] branches() {
        String[] names = state.branches.keys();
        Sorter.sort(names);
        return names;
    }

    public String branchId(String name) {
        return name == null ? null : state.branches.get(name);
    }

    public Commit headCommit() {
        String ref = branchId(state.head);
        return refCommit(ref == null ? state.head : ref);
    }

    public void save() {
        state.save();
    }

    public void setAuthor(String author) {
        String previous = state.author;
        if (previous.equals(author)) return;
        state.author = author == null ? "" : author;
        try {
            save();
        } catch (VcsException e) {
            state.author = previous;
            throw e;
        }
    }

    public Commit resolve(String version) {
        if (version == null || version.isEmpty()) throw new VcsException("missing version");
        int tilde = version.indexOf('~');
        String base = tilde < 0 ? version : version.substring(0, tilde);
        Commit commit;
        if (base.equals("HEAD")) commit = headCommit();
        else if (state.branches.containsKey(base)) commit = refCommit(branchId(base));
        else commit = graph.findByPrefix(lowerHex(base));
        if (tilde < 0) return commit;
        int steps = 0;
        if (tilde == version.length() - 1) throw badVersion(version);
        for (int i = tilde + 1; i < version.length(); i++) {
            int digit = version.charAt(i) - '0';
            if (digit < 0 || digit > 9 || steps > (Integer.MAX_VALUE - digit) / 10) throw badVersion(version);
            steps = steps * 10 + digit;
        }
        if (steps == 0) return commit;
        Commit ancestor = CommitGraph.ancestor(commit, steps);
        if (ancestor == null) throw badVersion(version);
        return ancestor;
    }

    private static VcsException badVersion(String version) {
        return new VcsException("unknown version " + version);
    }

    public DynamicArray<String> add(String path) {
        return addAll(new String[] {path});
    }

    public void unstage(String path) {
        unstageAll(new String[] {path});
    }

    DynamicArray<String> addAll(String[] paths) {
        return new Marking(workspace, state.index, store).run(paths, true, this);
    }

    void unstageAll(String[] paths) {
        new Marking(workspace, state.index, store).run(paths, false, this);
    }

    public Status status() {
        Operation cache = operation("status", head());
        Status result = Status.inspect(state.index, cache.entries);
        if (!cache.isEmpty()) publish(cache, true, state.history);
        return result;
    }

    public Commit commit(String message, String author) {
        if (message == null || message.isBlank()) throw new VcsException("empty commit message");
        if (state.index.stagedCount() == 0) throw new VcsException("nothing staged");
        try {
            Commit parent = headCommit();
            Operation op = operation("commit " + message, head());
            DynamicArray<FileChange> changes = new DynamicArray<>();
            for (String path : state.index.stagedPaths()) {
                IndexEntry before = state.index.get(path);
                String id = before.stagedDelete ? null : before.stagedId;
                IndexEntry after = id == null ? null : before.copy();
                if (after != null) {
                    after.headId = id;
                    after.stagedId = null;
                }
                op.entries.add(new Operation.IndexChange(path, before, after));
                changes.add(new FileChange(path, before.headId, id));
            }
            String tree = Trees.rebuild(store, tree(parent), changes);
            Commit commit = graph.add(tree, parent == null ? new Commit[0] : new Commit[] {parent},
                    authorFor(author), now(), message);
            record(moveHead(op, commit.id));
            return commit;
        } finally {
            store.discardPending();
        }
    }

    public void checkout(String target) {
        Status.requireClean(state.index);
        Commit current = headCommit();
        Commit next = resolve(target);
        String nextHead = state.branches.containsKey(target) ? target : id(next);
        if (nextHead.isEmpty()) throw new VcsException("cannot detach HEAD at an unborn branch");
        Operation op = operation("checkout " + target, nextHead);
        trackChanges(op, TreeDiff.diff(store, tree(current), tree(next)));
        record(op);
    }

    public void createBranch(String name) {
        createBranch(name, "HEAD");
    }

    public void createBranch(String name, String version) {
        if (!validBranchName(name)) throw new VcsException("invalid branch name: " + name);
        if (state.branches.containsKey(name)) throw new VcsException("branch already exists: " + name);
        Commit commit = resolve(version);
        Operation op = operation("branch " + name, head());
        op.branches.add(new Operation.BranchChange(name, null, id(commit)));
        record(op);
    }

    public void deleteBranch(String name, boolean force) {
        String ref = requiredBranch(name);
        if (head().equals(name)) throw new VcsException("cannot delete the current branch");
        Commit commit = refCommit(ref);
        Commit current = headCommit();
        if (!force && commit != null && (current == null || !CommitGraph.isAncestor(commit, current))) {
            throw new VcsException("branch is unmerged: " + name);
        }
        Operation op = operation("delete branch " + name, head());
        op.branches.add(new Operation.BranchChange(name, ref, null));
        record(op);
    }

    public String merge(String name, ConflictResolver resolver, String author) {
        Status.requireClean(state.index);
        Commit theirs = refCommit(requiredBranch(name));
        Commit ours = headCommit();
        if (theirs == null || ours != null && CommitGraph.isAncestor(theirs, ours)) return "Already up to date.";
        Operation op = operation("merge " + name, head());
        if (ours == null || CommitGraph.isAncestor(ours, theirs)) {
            trackChanges(op, TreeDiff.diff(store, tree(ours), tree(theirs)));
            record(moveHead(op, theirs.id));
            return "Fast-forward.";
        }
        try {
            Commit base = CommitGraph.commonAncestor(ours, theirs);
            DynamicArray<FileChange> changes = new MergePlan(store, resolver).changes(tree(base), tree(ours), tree(theirs));
            String tree = Trees.rebuild(store, ours.treeId, changes);
            Commit merged = graph.add(tree, new Commit[] {ours, theirs}, authorFor(author), now(), "Merge " + name);
            trackChanges(op, changes);
            record(moveHead(op, merged.id));
            return "Merged " + name + ".";
        } finally {
            store.discardPending();
        }
    }

    public Operation undo() {
        if (state.history.undoCount() == 0) throw new VcsException("nothing to undo");
        return replay(state.history.undoAt(0), false);
    }

    public Operation redo() {
        if (state.history.redoCount() == 0) throw new VcsException("nothing to redo");
        return replay(state.history.redoAt(0), true);
    }

    private Operation replay(Operation op, boolean forward) {
        History next = state.history.move(forward);
        apply(op, forward, next);
        return op;
    }

    private void trackChanges(Operation op, DynamicArray<FileChange> changes) {
        for (int i = 0; i < changes.size(); i++) {
            FileChange change = changes.get(i);
            IndexEntry after = change.newId == null ? null : new IndexEntry(change.path);
            if (after != null) after.headId = change.newId;
            op.entries.add(new Operation.IndexChange(change.path, state.index.get(change.path), after));
            op.files.add(change);
        }
    }

    private Operation moveHead(Operation op, String commitId) {
        String ref = branchId(head());
        if (ref != null) {
            op.branches.add(new Operation.BranchChange(head(), ref, commitId));
            return op;
        }
        Operation detached = operation(op.description, commitId);
        for (int i = 0; i < op.entries.size(); i++) detached.entries.add(op.entries.get(i));
        for (int i = 0; i < op.files.size(); i++) detached.files.add(op.files.get(i));
        return detached;
    }

    Operation operation(String description, String newHead) {
        return new Operation(description, head(), newHead);
    }

    void record(Operation op) {
        if (!op.isEmpty()) apply(op, true, state.history.record(op));
    }

    private void apply(Operation op, boolean forward, History next) {
        workspace.apply(op.workingChanges(forward), new Runnable() {
            public void run() {
                store.flush(new Runnable() {
                    public void run() {
                        publish(op, forward, next);
                    }
                });
            }
        });
    }

    private void publish(Operation op, boolean forward, History next) {
        History previous = state.history;
        IndexEntry[] entries = new IndexEntry[op.entries.size()];
        for (int i = 0; i < entries.length; i++) entries[i] = state.index.get(op.entries.get(i).path);
        op.update(state, forward);
        state.history = next;
        try {
            save();
        } catch (RuntimeException e) {
            op.update(state, !forward);
            state.history = previous;
            for (int i = 0; i < entries.length; i++) {
                if (entries[i] == null) state.index.remove(op.entries.get(i).path);
                else state.index.put(entries[i]);
            }
            throw e;
        }
    }

    private String requiredBranch(String name) {
        String ref = branchId(name);
        if (ref == null) throw new VcsException("unknown branch: " + name);
        return ref;
    }

    private Commit refCommit(String id) {
        if (id.isEmpty()) return null;
        Commit commit = graph.get(id);
        if (commit == null) throw badVersion(id);
        return commit;
    }

    private static String tree(Commit commit) { return commit == null ? null : commit.treeId; }
    private static String id(Commit commit) { return commit == null ? "" : commit.id; }
    private static long now() { return Instant.now().getEpochSecond(); }

    String authorFor(String explicit) {
        if (explicit != null) return explicit;
        if (!state.author.isEmpty()) return state.author;
        String environment = System.getenv("MVCS_AUTHOR");
        return environment == null || environment.isEmpty() ? System.getProperty("user.name", "") : environment;
    }

    static boolean validBranchName(String name) {
        if (name == null || name.isEmpty() || name.equals("HEAD") || name.charAt(0) == '-') return false;
        boolean hex = name.length() >= 4;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '-' && c != '_' && c != '.' && c != '/') return false;
            hex = hex && ObjectStore.isHex(lowerHex(c));
        }
        return !hex;
    }

    private static String lowerHex(String value) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < value.length(); i++) result.append(lowerHex(value.charAt(i)));
        return result.toString();
    }

    private static char lowerHex(char c) {
        return c >= 'A' && c <= 'F' ? (char) (c - 'A' + 'a') : c;
    }
}

// Builds index deltas for recursive staging and unstaging before the command is published.
final class Marking {
    private final Workspace workspace;
    private final Index index;
    private final ObjectStore store;

    Marking(Workspace workspace, Index index, ObjectStore store) {
        this.workspace = workspace;
        this.index = index;
        this.store = store;
    }

    DynamicArray<String> run(String[] inputs, boolean add, Repository repo) {
        String[] paths = new String[inputs.length];
        for (int i = 0; i < paths.length; i++) paths[i] = workspace.relative(inputs[i]);
        Operation op = repo.operation((add ? "add " : "unstage ") + String.join(" ", paths), repo.head());
        DynamicArray<String> skipped = new DynamicArray<>();
        try {
            if (add) {
                HashMap<Boolean> textFiles = new HashMap<>();
                for (String path : paths) stage(path, op, textFiles, skipped);
            } else {
                for (String marked : index.stagedPaths()) if (withinAny(paths, marked)) change(op, marked, null, false);
            }
            repo.record(op);
            return skipped;
        } finally {
            store.discardPending();
        }
    }

    private void stage(String path, Operation op, HashMap<Boolean> textFiles, DynamicArray<String> skipped) {
        Path visible = index.visiblePath(Path.of(path));
        if (visible == null) return;
        boolean directory = Files.isDirectory(visible, LinkOption.NOFOLLOW_LINKS);
        HashMap<Boolean> seen = new HashMap<>();
        for (String file : index.scan(path)) {
            seen.put(file, true);
            Boolean text = textFiles.get(file);
            if (text != null) {
                if (!text && !directory) throw new Index.NonTextFile(Path.of(file));
                continue;
            }
            try {
                byte[] bytes = index.readText(Path.of(file));
                change(op, file, store.put("blob", bytes), true);
                textFiles.put(file, true);
            } catch (Index.NonTextFile e) {
                if (!directory) throw e;
                textFiles.put(file, false);
                skipped.add(file);
            }
        }
        boolean matched = seen.size() != 0;
        for (String tracked : index.paths()) {
            if (within(path, tracked)) {
                matched = true;
                if (!seen.containsKey(tracked) && !textFiles.containsKey(tracked)) {
                    change(op, tracked, null, true);
                    textFiles.put(tracked, true);
                }
            }
        }
        if (!matched && !directory) {
            throw new VcsException("path does not exist: " + path);
        }
    }

    private void change(Operation op, String path, String blob, boolean add) {
        IndexEntry before = index.get(path);
        IndexEntry after = before == null ? new IndexEntry(path) : before.copy();
        after.stagedId = add && !Operation.same(blob, after.headId) ? blob : null;
        after.stagedDelete = add && blob == null && after.headId != null;
        if (before != null && Operation.same(before.stagedId, after.stagedId)
                && before.stagedDelete == after.stagedDelete) return;
        if (after.headId == null && after.stagedId == null) after = null;
        if (before != null || after != null) op.entries.add(new Operation.IndexChange(path, before, after));
    }

    private static boolean within(String root, String path) {
        return root.equals(".") || path.equals(root) || path.startsWith(root + "/");
    }

    private static boolean withinAny(String[] roots, String path) {
        for (String root : roots) if (within(root, path)) return true;
        return false;
    }
}

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Random;

// Exercises storage, workspace indexing, and ancestry against independent references.
public class TestStorage {
    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("mvcs-storage-");
        try {
            testObjects(temp);
            testText();
            testTrees(temp);
            testIndex(Files.createDirectory(temp.resolve("workspace")));
            testCommitReload(temp);
            testGraphs(temp);
            System.out.println("TestStorage: all pass");
        } finally {
            removeTemp(temp);
        }
    }

    private static void testObjects(Path temp) throws Exception {
        Path file = temp.resolve("objects.txt");
        ObjectStore store = new ObjectStore(file);
        byte[] bytes = utf8("first\nline\0");
        String first = store.put("blob", bytes);
        check(first.equals(store.put("blob", bytes)), "pending dedup");
        bytes[0] = 'X';
        check(contents(store.get(first)).equals("first\nline\0"), "put keeps its own bytes");
        check(!Files.exists(file), "pending put stays in memory");
        String empty = store.put("tree", new byte[0]);
        store.flush();

        byte[] saved = Files.readAllBytes(file);
        String firstRecord = "blob " + first + " 11\nfirst\nline\0\n";
        String emptyRecord = "tree " + empty + " 0\n\n";
        check(new String(saved, StandardCharsets.UTF_8).equals(firstRecord + emptyRecord), "record format");
        ObjectStore loaded = new ObjectStore(file);
        StoredObject firstObject = loaded.get(first);
        StoredObject emptyObject = loaded.get(empty);
        check(firstObject.buf == emptyObject.buf && firstObject.off > 0 && emptyObject.len == 0, "shared load buffer");
        check(loaded.verifyAll() == 2, "verify count");
        loaded.put("blob", utf8("first\nline\0"));
        loaded.flush();
        check(Files.size(file) == saved.length, "persisted dedup");

        String dropped = loaded.put("blob", utf8("drop me"));
        loaded.discardPending();
        expectError("unknown object", () -> loaded.get(dropped));
        check(loaded.verifyAll() == 2, "discard only removes pending records");

        String lastId = ObjectStore.hash("blob", utf8("unfinished"), 0, 10);
        String lastRecord = "blob " + lastId + " 10\nunfinished\n";
        for (int cut = 1; cut < lastRecord.length(); cut++) {
            Files.write(file, utf8(firstRecord + emptyRecord + lastRecord.substring(0, cut)));
            ObjectStore cutStore = new ObjectStore(file);
            check(cutStore.verifyAll() == 2, "truncated record ignored at " + cut);
            expectError("unknown object", () -> cutStore.get(lastId));
            check(Files.size(file) == saved.length + cut, "recovery waits for write");
            String replacement = cutStore.put("blob", utf8("replacement"));
            cutStore.flush();
            ObjectStore reopened = new ObjectStore(file);
            check(reopened.verifyAll() == 3 && contents(reopened.get(replacement)).equals("replacement"),
                    "truncate before append at " + cut);
        }

        byte[] altered = saved.clone();
        altered[firstObject.off] ^= 1;
        Files.write(file, altered);
        ObjectStore tampered = new ObjectStore(file);
        check(tampered.get(empty).type.equals("tree"), "valid objects still accessible");
        expectError("object " + first.substring(0, 8) + " was altered", () -> tampered.get(first));
        expectError(first, () -> tampered.verifyAll());

        Files.write(file, utf8(firstRecord + "bogus"));
        expectError("object store is damaged at byte " + firstRecord.length(), () -> new ObjectStore(file));
        Files.write(file, utf8(firstRecord.substring(0, firstRecord.length() - 1) + "x" + emptyRecord));
        expectError("object store is damaged at byte 0", () -> new ObjectStore(file));
    }

    private static void testText() {
        String[] samples = {"", "plain", "\\e", "a b\tc\nd\re\\", "İstanbul 海 🌊", " a\f\u000b\u2003\u00a0b "};
        for (String sample : samples) {
            String escaped = Text.escape(sample);
            check(!escaped.isEmpty(), "empty field has a code");
            for (int i = 0; i < escaped.length(); i++) {
                char c = escaped.charAt(i);
                check(!Character.isWhitespace(c) && !Character.isSpaceChar(c), "escaped field has whitespace");
            }
            check(Text.unescape(escaped).equals(sample), "escape round trip");
        }
        expectError("Invalid escaped text", () -> Text.unescape("trailing\\"));
        expectError("Invalid escaped text", () -> Text.unescape("\\u11x2"));
    }

    private static void testTrees(Path temp) {
        ObjectStore store = new ObjectStore(temp.resolve("trees.txt"));
        String[] blobs = {store.put("blob", utf8("red")), store.put("blob", utf8("blue"))};
        String special = "file name\twith\nline\\";
        String[] candidates = {"a", "a/b", "a/b/deep", "a/c", "dir/leaf", "dir/" + special, "z", special};
        Random random = new Random(72016);
        HashMap<String> oldFiles = new HashMap<>();
        for (int round = 0; round < 250; round++) {
            HashMap<String> newFiles = new HashMap<>();
            for (String path : candidates) {
                if (random.nextBoolean() && !collides(newFiles, path)) {
                    newFiles.put(path, blobs[random.nextInt(blobs.length)]);
                }
            }
            String oldRoot = buildTree(store, oldFiles, "");
            String newRoot = buildTree(store, newFiles, "");
            DynamicArray<FileChange> reference = flatDiff(oldFiles, newFiles);
            check(Trees.rebuild(store, oldRoot, reference).equals(newRoot), "rebuild vs scratch at " + round);
            DynamicArray<FileChange> actual = TreeDiff.diff(store, oldRoot, newRoot);
            compareChanges(actual, reference);
            check(Trees.rebuild(store, oldRoot, actual).equals(newRoot), "rebuild from tree diff");
            for (String path : newFiles.keys()) {
                check(Trees.find(store, newRoot, path).id.equals(newFiles.get(path)), "find " + path);
            }
            oldFiles = newFiles;
        }

        String unloaded = "0".repeat(64);
        String root = store.put("tree", Trees.serialize(new TreeEntry[] {
            new TreeEntry("tree", unloaded, "unchanged"), new TreeEntry("blob", blobs[0], special)
        }));
        DynamicArray<FileChange> edits = new DynamicArray<>();
        edits.add(new FileChange(special, blobs[0], blobs[1]));
        String updated = Trees.rebuild(store, root, edits);
        check(Trees.find(store, updated, "unchanged").id.equals(unloaded), "unchanged tree ID reused");
        compareChanges(TreeDiff.diff(store, root, updated), edits);
        check(TreeDiff.diff(store, unloaded, unloaded).size() == 0, "equal root IDs skipped");
        DynamicArray<FileChange> added = TreeDiff.diff(store, null, buildTree(store, oldFiles, ""));
        compareChanges(added, flatDiff(new HashMap<String>(), oldFiles));

        DynamicArray<FileChange> collision = new DynamicArray<>();
        collision.add(new FileChange(special + "/child", null, blobs[0]));
        expectError("file/directory collision", () -> Trees.rebuild(store, root, collision));
    }

    private static boolean collides(HashMap<String> files, String candidate) {
        for (String path : files.keys()) {
            if (path.startsWith(candidate + "/") || candidate.startsWith(path + "/")) return true;
        }
        return false;
    }

    // Build each directory directly from a flat map without applying edits.
    private static String buildTree(ObjectStore store, HashMap<String> files, String prefix) {
        HashMap<TreeEntry> entries = new HashMap<>();
        for (String path : files.keys()) {
            if (!path.startsWith(prefix)) continue;
            String relative = path.substring(prefix.length());
            int slash = relative.indexOf('/');
            if (slash < 0) {
                entries.put(relative, new TreeEntry("blob", files.get(path), relative));
            } else {
                String directory = relative.substring(0, slash);
                if (!entries.containsKey(directory)) {
                    String id = buildTree(store, files, prefix + directory + "/");
                    entries.put(directory, new TreeEntry("tree", id, directory));
                }
            }
        }
        TreeEntry[] children = new TreeEntry[entries.size()];
        int i = 0;
        for (String name : entries.keys()) children[i++] = entries.get(name);
        return store.put("tree", Trees.serialize(children));
    }

    private static DynamicArray<FileChange> flatDiff(HashMap<String> before, HashMap<String> after) {
        DynamicArray<FileChange> changes = new DynamicArray<>();
        for (String path : before.keys()) {
            String oldId = before.get(path);
            String newId = after.get(path);
            if (!oldId.equals(newId)) changes.add(new FileChange(path, oldId, newId));
        }
        for (String path : after.keys()) {
            if (!before.containsKey(path)) changes.add(new FileChange(path, null, after.get(path)));
        }
        return changes;
    }

    private static void compareChanges(DynamicArray<FileChange> actual, DynamicArray<FileChange> expected) {
        check(actual.size() == expected.size(), "number of file changes");
        HashMap<FileChange> byPath = new HashMap<>();
        for (int i = 0; i < actual.size(); i++) {
            FileChange change = actual.get(i);
            check(!byPath.containsKey(change.path), "duplicate changed path " + change.path);
            byPath.put(change.path, change);
        }
        for (int i = 0; i < expected.size(); i++) {
            FileChange want = expected.get(i);
            FileChange found = byPath.get(want.path);
            check(found != null && equal(found.oldId, want.oldId) && equal(found.newId, want.newId),
                    "wrong file change " + want.path);
        }
    }

    private static void testIndex(Path root) throws Exception {
        Index index = new Index(root);
        Path dir = Files.createDirectory(root.resolve("dir"));
        Path metadata = Files.createDirectory(root.resolve(".mvcs"));
        Path nestedMetadata = Files.createDirectory(dir.resolve(".mvcs"));
        Files.writeString(metadata.resolve("hidden"), "text");
        Files.writeString(nestedMetadata.resolve("hidden"), "text");
        Path file = dir.resolve("text");
        Files.writeString(file, "old");
        Files.writeString(root.resolve("another"), "text");
        Files.createSymbolicLink(root.resolve("link"), file);
        Files.createSymbolicLink(root.resolve("dir-link"), dir);
        String[] paths = index.scan();
        check(paths.length == 2 && paths[0].equals("another") && paths[1].equals("dir/text"), "scan filters");
        check(index.scan("dir").length == 1 && index.scan("dir-link/text").length == 0, "targeted scans");
        expectError("not a regular file", () -> index.hashOf(root.resolve("link"), null));
        expectError("not a regular file", () -> index.hashOf(root.resolve("dir-link/text"), null));

        IndexEntry entry = new IndexEntry("dir/text");
        index.put(entry);
        FileTime fixed = FileTime.from(Instant.ofEpochSecond(1_700_000_000L, 123_456_789));
        Files.setLastModifiedTime(file, fixed);
        String old = index.hashOf(file, entry);
        check(entry.cachedId.equals(old) && entry.cachedSize == 3
                && entry.cachedMtime == 1_700_000_000_123_456_789L, "nanosecond cache metadata");
        Files.writeString(file, "new");
        Files.setLastModifiedTime(file, fixed);
        index.setSavedAtNanos(entry.cachedMtime + 50_000_001L);
        check(index.hashOf(file, entry).equals(old), "old timestamps can reuse cached hash");
        index.setSavedAtNanos(entry.cachedMtime + 50_000_000L);
        String current = index.hashOf(file, entry);
        check(!current.equals(old), "timestamp at margin requires reading");
        index.setSavedAtNanos(entry.cachedMtime + 50_000_001L);
        Files.writeString(file, "new length");
        Files.setLastModifiedTime(file, fixed);
        check(!index.hashOf(file, entry).equals(current), "size change invalidates cache");

        index.stage(entry, current);
        check(index.stagedCount() == 1 && index.stagedPaths()[0].equals(entry.path), "stage new file");
        entry.headId = current;
        index.stage(entry, current);
        check(index.stagedCount() == 0, "staging HEAD clears marking");
        index.stage(entry, null);
        check(index.stagedCount() == 1 && entry.stagedDelete, "stage deletion");
        index.unstage(entry);
        check(index.stagedCount() == 0 && !entry.stagedDelete, "unstage");
        index.stage(entry, old);
        check(index.remove(entry.path) == entry && index.stagedCount() == 0, "remove clears staged entry");

        Files.write(file, new byte[] {'a', 0});
        expectError("not a text file", () -> index.hashOf(file, null));
        Files.write(file, new byte[] {(byte) 0xc3, (byte) 0x28});
        expectError("not a text file", () -> index.hashOf(file, null));
    }

    private static void testCommitReload(Path temp) {
        Path path = temp.resolve("commits.txt");
        ObjectStore store = new ObjectStore(path);
        CommitGraph graph = new CommitGraph(store);
        String treeId = store.put("tree", new byte[0]);
        Commit root = graph.add(treeId, new Commit[0], "", -10, "initial\nmessage\n");
        Commit left = graph.add(treeId, new Commit[] {root}, "left", 50, "left");
        Commit right = graph.add(treeId, new Commit[] {root}, "right", 40, "right");
        Commit merge = graph.add(treeId, new Commit[] {left, right}, "name\twith space", 12, "\nmerged");
        store.flush();
        Commit dropped = graph.add(treeId, new Commit[] {merge}, "", 0, "drop");
        store.discardPending();
        check(graph.get(dropped.id) == null && graph.get(merge.id) == merge, "discard pending commit");
        check(graph.add(treeId, new Commit[] {merge}, "", 0, "drop").id.equals(dropped.id), "restage commit");
        CommitGraph reopened = new CommitGraph(new ObjectStore(path));
        Commit loaded = reopened.findByPrefix(merge.id.substring(0, 12));
        check(loaded.id.equals(merge.id) && loaded.parents.length == 2
                && loaded.parents[0] == reopened.get(left.id) && loaded.parents[1] == reopened.get(right.id),
                "commit parent reload");
        check(loaded.author.equals(merge.author) && loaded.message.equals(merge.message)
                && loaded.treeId.equals(treeId) && loaded.time == 12, "commit fields");
        Commit loadedRoot = CommitGraph.ancestor(loaded, 2);
        check(loadedRoot.id.equals(root.id) && loadedRoot.author.isEmpty() && loadedRoot.time == -10
                && loadedRoot.message.equals(root.message), "first-parent ancestor and root fields");
        check(CommitGraph.ancestor(loaded, 3) == null && CommitGraph.ancestor(loaded, -1) == null,
                "ancestor range");
        expectError("unknown commit", () -> reopened.findByPrefix(treeId));
        expectError("unknown commit", () -> reopened.findByPrefix("abc"));
    }

    private static void testGraphs(Path temp) {
        Random random = new Random(1405);
        for (int round = 0; round < 240; round++) {
            ObjectStore store = new ObjectStore(temp.resolve("random-graph-" + round));
            CommitGraph graph = new CommitGraph(store);
            String tree = store.put("tree", new byte[0]);
            int count = 12 + random.nextInt(22);
            Commit[] commits = new Commit[count];
            int[][] parents = new int[count][];
            int[] generation = new int[count];
            for (int i = 0; i < count; i++) {
                parents[i] = randomParents(random, i);
                Commit[] resolved = new Commit[parents[i].length];
                int max = 0;
                for (int j = 0; j < resolved.length; j++) {
                    int p = parents[i][j];
                    resolved[j] = commits[p];
                    max = Math.max(max, generation[p]);
                }
                generation[i] = max + 1;
                commits[i] = graph.add(tree, resolved, "author", random.nextInt(4), "commit " + i);
                check(commits[i].generation == generation[i], "generation");
            }
            boolean[][] reachable = new boolean[count][count];
            for (int i = 0; i < count; i++) markAncestors(i, parents, reachable[i]);
            for (int i = 0; i < count; i++) {
                checkDepths(i, commits, parents, reachable[i]);
                for (int j = 0; j < count; j++) {
                    check(CommitGraph.isAncestor(commits[i], commits[j]) == reachable[j][i], "isAncestor");
                    Commit common = bruteCommon(commits, generation, reachable[i], reachable[j]);
                    check(CommitGraph.commonAncestor(commits[i], commits[j]) == common, "commonAncestor");
                }
            }
        }
        testLongLinearGraph(temp);
    }

    private static int[] randomParents(Random random, int i) {
        if (i < 2) return new int[0];
        if (i == 2) return new int[] {0, 1};
        int first = random.nextInt(i);
        int kind = random.nextInt(10);
        if (kind == 0) return new int[0];
        if (kind < 6) return new int[] {first};
        int second = random.nextInt(i - 1);
        if (second >= first) second++;
        return new int[] {first, second};
    }

    private static void markAncestors(int i, int[][] parents, boolean[] reachable) {
        if (reachable[i]) return;
        reachable[i] = true;
        for (int p : parents[i]) markAncestors(p, parents, reachable);
    }

    private static void checkDepths(int i, Commit[] commits, int[][] parents, boolean[] reachable) {
        DynamicArray<Integer> chain = new DynamicArray<>();
        int current = i;
        while (parents[current].length > 0) {
            chain.add(current);
            current = parents[current][0];
        }
        chain.add(current);
        boolean linear = true;
        for (int j = 0; j < reachable.length; j++) {
            if (reachable[j] && parents[j].length == 2) linear = false;
        }
        check(commits[i].depth == chain.size() - 1 && commits[i].linear == linear, "depth and linear flag");
        for (int step = 0; step < chain.size(); step++) {
            Commit expected = commits[chain.get(step)];
            check(CommitGraph.ancestor(commits[i], step) == expected, "ancestor");
            check(CommitGraph.atDepth(commits[i], chain.size() - 1 - step) == expected, "atDepth");
        }
    }

    private static Commit bruteCommon(Commit[] commits, int[] generations, boolean[] a, boolean[] b) {
        int best = -1;
        for (int i = 0; i < commits.length; i++) {
            if (!a[i] || !b[i]) continue;
            if (best < 0 || generations[i] > generations[best]
                    || generations[i] == generations[best] && (commits[i].time > commits[best].time
                    || commits[i].time == commits[best].time && commits[i].id.compareTo(commits[best].id) > 0)) {
                best = i;
            }
        }
        return best < 0 ? null : commits[best];
    }

    private static void testLongLinearGraph(Path temp) {
        ObjectStore store = new ObjectStore(temp.resolve("linear-graph"));
        CommitGraph graph = new CommitGraph(store);
        String tree = store.put("tree", new byte[0]);
        Commit root = graph.add(tree, new Commit[0], "", 0, "");
        Commit a = root;
        Commit b = root;
        HashMap<String> prefixes = new HashMap<>();
        String ambiguous = null;
        for (int i = 0; i < 4096; i++) {
            a = graph.add(tree, new Commit[] {a}, "", i, "a");
            b = graph.add(tree, new Commit[] {b}, "", i, "b");
            String prefix = a.id.substring(0, 4);
            if (prefixes.containsKey(prefix)) ambiguous = prefix;
            prefixes.put(prefix, a.id);
        }
        check(CommitGraph.atDepth(a, 0) == root && CommitGraph.lastVisited < 100, "logarithmic atDepth");
        check(CommitGraph.commonAncestor(a, b) == root && CommitGraph.lastVisited < 150, "logarithmic linear LCA");
        check(ambiguous != null, "prefix collision fixture");
        String prefix = ambiguous;
        expectError("ambiguous commit prefix", () -> graph.findByPrefix(prefix));
    }

    private static boolean equal(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String contents(StoredObject object) {
        return new String(object.buf, object.off, object.len, StandardCharsets.UTF_8);
    }

    private static void expectError(String message, Runnable work) {
        try {
            work.run();
        } catch (VcsException e) {
            check(e.getMessage().contains(message), "expected " + message + ", got " + e.getMessage());
            return;
        }
        throw new AssertionError("expected error: " + message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void removeTemp(Path path) throws Exception {
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            for (java.io.File child : path.toFile().listFiles()) removeTemp(child.toPath());
        }
        Files.delete(path);
    }
}

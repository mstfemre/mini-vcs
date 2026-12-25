import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

// Exercises repository commands, transactional refusals, and durable undo and redo.
public final class TestRepository {
    private static final String AUTHOR = "A User\t\\";
    private static final ConflictResolver OURS = new ConflictResolver() {
        public String[] resolveLines(String path, MergeChunk chunk) { return chunk.ours; }
        public int resolveDelete(String path, boolean oursDeleted) { return 1; }
    };
    private static final ConflictResolver THEIRS = new ConflictResolver() {
        public String[] resolveLines(String path, MergeChunk chunk) { return chunk.theirs; }
        public int resolveDelete(String path, boolean oursDeleted) { return 2; }
    };

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("mvcs-repository-");
        try {
            staging(temp.resolve("staging"));
            references(temp.resolve("refs"));
            checkout(temp.resolve("checkout"));
            merges(temp.resolve("merges"));
            mergeDeletesAndCollisions(temp.resolve("merge-deletes"));
            undoAndFailures(temp.resolve("failures"));
            workspaceRollback(temp.resolve("workspace"));
            malformed(temp.resolve("malformed"));
            randomSequences(temp.resolve("random"));
            System.out.println("TestRepository: all tests passed (120 randomized sequences)");
        } finally {
            remove(temp);
        }
    }

    private static void staging(Path root) throws IOException {
        Repository repo = repository(root);
        reject(repo, "init", "", "initialize");
        reject(repo, "undo", "", "nothing");
        reject(repo, "redo", "", "nothing");
        reject(repo, "commit", "", "empty");
        reject(repo, "commit", "message", "nothing staged");
        reject(repo, "add", "missing", "does not exist");
        reject(repo, "add", "../other", "invalid workspace path");
        reject(repo, "add", "", "missing workspace path");
        put(root, "a directory/z.txt", "last\n");
        put(root, "a directory/ a\t\\.txt", "first\r\n");
        put(root, ".mvcs/ignored", "ignore");
        put(root, "folder/.mvcs/ignored", "ignore");
        Path invalid = root.resolve("z-invalid");
        Files.write(invalid, new byte[] {'a', 0, 'b'});
        reject(repo, "add", "z-invalid", "not a text file: z-invalid");
        Files.write(invalid, new byte[] {(byte) 0xff});
        reject(repo, "add", "z-invalid", "not a text file: z-invalid");
        DynamicArray<String> skipped = repo.add(".");
        check(skipped.size() == 1 && skipped.get(0).equals("z-invalid"), "directory skips invalid text");
        check(repo.status().staged.length == 2, "directory stages text alongside skipped files");
        repo.unstage(".");
        Files.delete(invalid);

        check(Arrays.equals(repo.status().untracked, new String[] {"a directory/ a\t\\.txt", "a directory/z.txt"}),
                "sorted untracked");
        repo.add("a directory");
        Status staged = repo.status();
        check(staged.staged.length == 2 && staged.staged[0].kind == Status.Kind.NEW
                && staged.staged[0].path.endsWith(" a\t\\.txt"), "sorted staged new");
        repo.unstage("a directory");
        check(repo.status().staged.length == 0, "unstage directory");
        repo.undo();
        repo.redo();
        repo.add(".");
        untouched(repo, "add", ".");
        repo.setAuthor(AUTHOR);
        Commit first = repo.commit("initial\nmessage", null);
        check(first.message.equals("initial\nmessage") && first.author.equals(AUTHOR), "author and multiline message");
        repo = Repository.open(root.resolve("a directory"));
        check(repo.root().equals(root) && repo.author().equals(AUTHOR), "open ancestor and stored author");

        put(root, "a directory/z.txt", "changed\n");
        check(Arrays.equals(repo.status().modified, new String[] {"a directory/z.txt"}), "modified tracked");
        repo.add("a directory/z.txt");
        check(repo.status().staged[0].kind == Status.Kind.MODIFIED, "staged modification");
        put(root, "a directory/z.txt", "last\n");
        repo.add("a directory/z.txt");
        check(repo.status().staged.length == 0, "adding head content clears the mark");
        Files.delete(root.resolve("a directory/z.txt"));
        check(Arrays.equals(repo.status().deleted, new String[] {"a directory/z.txt"}), "deleted tracked");
        repo.add(".");
        check(repo.status().staged[0].kind == Status.Kind.DELETED, "staged deletion");
        repo.unstage(".");
        check(repo.status().staged.length == 0 && repo.status().deleted.length == 1, "unstage deletion");
        repo.add("a directory/z.txt");
        Commit second = repo.commit("delete", AUTHOR);
        check(Trees.find(repo.objects(), second.treeId, "a directory/z.txt") == null, "committed deletion");
        repo = Repository.open(root);
        repo.undo();
        check(repo.headCommit().id.equals(first.id) && repo.entry("a directory/z.txt").stagedDelete
                && !Files.exists(root.resolve("a directory/z.txt")), "undo commit restores stage without editing files");
        repo.redo();
        put(root, "a directory/new", "new");
        repo.add("a directory/new");
        Files.delete(root.resolve("a directory/new"));
        repo.add("a directory/new");
        check(repo.entry("a directory/new") == null, "removing staged-only file clears the mark");
        Path binaryTracked = root.resolve("a directory/ a\t\\.txt");
        Files.write(binaryTracked, new byte[] {0});
        reject(repo, "status", "", "not a text file");
        put(root, "a directory/ a\t\\.txt", "first\r\n");
        repo.status();
        check(Repository.open(root).entry("a directory/ a\t\\.txt").cachedId != null, "status cache persisted");
        untouched(repo, "status", "");
    }

    private static void references(Path root) throws IOException {
        Files.createDirectory(root);
        rejectOpen(root, "no repository");
        Repository repo = Repository.init(root);
        check(repo.head().equals("main") && repo.resolve("HEAD") == null && repo.branchId("main").isEmpty(),
                "unborn main");
        repo.createBranch("empty");
        repo.checkout("empty");
        check(repo.head().equals("empty") && repo.headCommit() == null, "attach unborn branch");
        reject(repo, "checkout", "HEAD", "unborn");
        repo.checkout("main");
        repo.deleteBranch("empty", false);
        Commit first = commitFile(repo, "file", "one", "first");
        Commit second = commitFile(repo, "file", "two", "second");
        check(repo.resolve("HEAD~1").id.equals(first.id) && repo.resolve("main~0").id.equals(second.id),
                "resolve ancestors");
        check(repo.resolve(first.id.substring(0, 12).toUpperCase(java.util.Locale.ROOT)).id.equals(first.id),
                "resolve hexadecimal prefix");
        reject(repo, "resolve", "HEAD~2", "unknown");
        reject(repo, "resolve", "HEAD~-1", "unknown");
        reject(repo, "resolve", "HEAD~2147483648", "unknown");
        reject(repo, "resolve", "HEAD~", "unknown");
        reject(repo, "resolve", first.id.substring(0, 3), "unknown");
        reject(repo, "resolve", "missing", "unknown");
        for (String name : new String[] {"HEAD", "beef", "BEEF", "-name", "a b", "a~1", ""}) {
            reject(repo, "branch", name, "invalid branch");
        }
        reject(repo, "branch", "main", "already exists");
        reject(repo, "delete", "main", "current");
        reject(repo, "delete", "nope", "unknown branch");
        repo.createBranch("release/v1._-x", "HEAD~1");
        check(repo.resolve("release/v1._-x").id.equals(first.id), "branch at version");
        repo.deleteBranch("release/v1._-x", false);
        repo.checkout(first.id);
        check(repo.head().equals(first.id), "detached HEAD");
        reject(repo, "delete", "main", "unmerged");
        repo.deleteBranch("main", true);
        Commit detached = commitFile(repo, "file", "three", "detached");
        check(repo.head().equals(detached.id) && repo.branches().length == 0, "detached commit advances HEAD");
        repo.undo();
        check(repo.head().equals(first.id) && repo.entry("file").stagedId != null, "undo detached commit");
        repo = Repository.open(root);
        repo.redo();
        check(repo.head().equals(detached.id), "redo detached commit");
    }

    private static void checkout(Path root) throws IOException {
        Repository repo = repository(root);
        put(root, "x", "file");
        put(root, "unchanged", "same");
        repo.add(".");
        repo.commit("file", AUTHOR);
        repo.createBranch("directory");
        repo.checkout("directory");
        Files.delete(root.resolve("x"));
        put(root, "x/sub/y", "nested");
        repo.add(".");
        repo.commit("directory", AUTHOR);
        Files.setLastModifiedTime(root.resolve("unchanged"), FileTime.fromMillis(12345));
        untouched(repo, "checkout", "directory");
        put(root, "x/extra", "untracked");
        reject(repo, "checkout", "main", "untracked");
        Files.delete(root.resolve("x/extra"));
        Files.createDirectory(root.resolve("x/empty"));
        reject(repo, "checkout", "main", "untracked");
        Files.delete(root.resolve("x/empty"));

        put(root, "x/sub/y", "edited");
        reject(repo, "checkout", "main", "local changes");
        repo.add("x/sub/y");
        reject(repo, "checkout", "main", "staged changes");
        repo.unstage(".");
        Files.delete(root.resolve("x/sub/y"));
        reject(repo, "checkout", "main", "local changes");
        put(root, "x/sub/y", "nested");
        repo.checkout("main");
        check(Files.isRegularFile(root.resolve("x")) && Files.readString(root.resolve("x")).equals("file"),
                "checkout directory to file");
        check(Files.getLastModifiedTime(root.resolve("unchanged")).toMillis() == 12345, "unchanged path untouched");
        repo = Repository.open(root);
        repo.undo();
        check(Files.readString(root.resolve("x/sub/y")).equals("nested"), "undo directory replacement");
        repo.redo();
        repo.checkout("directory");
        check(Files.readString(root.resolve("x/sub/y")).equals("nested"), "checkout file to directory");

        repo.createBranch("deleted");
        repo.checkout("deleted");
        Files.delete(root.resolve("x/sub/y"));
        repo.add(".");
        repo.commit("delete nested", AUTHOR);
        repo.checkout("directory");
        repo.checkout("deleted");
        check(!Files.exists(root.resolve("x")), "checkout prunes empty parent directories");
        Files.createDirectory(root.resolve("x"));
        Files.createDirectory(root.resolve("x/sub"));
        Files.createDirectory(root.resolve("x/sub/y"));
        reject(repo, "checkout", "directory", "untracked");
        Files.delete(root.resolve("x/sub/y"));
        Files.createSymbolicLink(root.resolve("x/sub/y"), root.resolve("unchanged"));
        check(repo.status().untracked.length == 0, "symlinks ignored by status");
        reject(repo, "checkout", "directory", "untracked");
        check(Files.readString(root.resolve("unchanged")).equals("same"), "symlink target untouched");
    }

    private static void merges(Path root) throws IOException {
        Repository repo = repository(root);
        commitFile(repo, "story", "base\nkeep\nlast\n", "base");
        repo.createBranch("side");
        repo.checkout("side");
        Commit side = commitFile(repo, "story", "incoming\nkeep\nlast\n", "side");
        repo.checkout("main");
        check(repo.merge("side", null, AUTHOR).equals("Fast-forward.") && repo.headCommit().id.equals(side.id),
                "fast-forward");
        untouched(repo, "merge", "side");
        check(repo.merge("side", null, AUTHOR).equals("Already up to date."), "up-to-date result");
        repo.undo();
        commitFile(repo, "story", "base\nkeep\nlocal\n", "local");
        repo.merge("side", null, AUTHOR);
        check(repo.headCommit().parents.length == 2
                && Files.readString(root.resolve("story")).equals("incoming\nkeep\nlocal\n"), "clean three-way merge");
        repo = Repository.open(root);
        repo.undo();
        check(Files.readString(root.resolve("story")).equals("base\nkeep\nlocal\n"), "undo merge");
        repo.redo();
        repo.createBranch("conflict");
        repo.checkout("conflict");
        commitFile(repo, "story", "theirs\nkeep\nlocal\n", "conflict side");
        commitFile(repo, "extra", "unrelated", "extra");
        commitFile(repo, "z-ending", "their ending\n", "their ending");
        repo.checkout("main");
        commitFile(repo, "story", "ours\nkeep\nlocal\n", "conflict main");
        commitFile(repo, "z-ending", "our ending\n", "our ending");
        reject(repo, "merge", "unknown", "unknown branch");
        reject(repo, "merge-null", "conflict", "merge conflict");
        reject(repo, "merge-abort", "conflict", "abort");
        int objects = repo.objects().verifyAll();
        reject(repo, "merge-late-abort", "conflict", "late abort");
        check(repo.objects().verifyAll() == objects, "late abort discards pending objects");
        put(root, "extra", "untracked");
        reject(repo, "merge", "conflict", "untracked");
        Files.delete(root.resolve("extra"));
        put(root, "story", "unsaved");
        reject(repo, "merge", "conflict", "local changes");
        repo.add("story");
        reject(repo, "merge", "conflict", "staged changes");
        repo.unstage(".");
        put(root, "story", "ours\nkeep\nlocal\n");
        repo.merge("conflict", THEIRS, AUTHOR);
        check(Files.readString(root.resolve("story")).equals("theirs\nkeep\nlocal\n")
                && Files.readString(root.resolve("extra")).equals("unrelated"), "resolved line conflict");
        check(repo.headCommit().parents.length == 2, "merge parents");
    }

    private static void mergeDeletesAndCollisions(Path root) throws IOException {
        Repository repo = repository(root);
        commitFile(repo, "file", "base", "base");
        repo.createBranch("remove");
        repo.checkout("remove");
        Files.delete(root.resolve("file"));
        repo.add(".");
        repo.commit("remove", AUTHOR);
        repo.checkout("main");
        commitFile(repo, "file", "modified", "modify");
        reject(repo, "merge-abort", "remove", "abort");
        reject(repo, "merge-invalid-choice", "remove", "invalid conflict choice");
        repo.merge("remove", OURS, AUTHOR);
        check(Files.readString(root.resolve("file")).equals("modified"), "keep ours in delete/modify conflict");
        repo.undo();
        repo.merge("remove", THEIRS, AUTHOR);
        check(!Files.exists(root.resolve("file")), "keep their deletion");
        repo.undo();
        repo.checkout("remove");
        repo.merge("main", THEIRS, AUTHOR);
        check(Files.readString(root.resolve("file")).equals("modified"), "keep their modification");

        repo.createBranch("folder");
        repo.checkout("folder");
        commitFile(repo, "node/nested", "nested", "folder");
        repo.checkout("remove");
        commitFile(repo, "node", "blob", "file");
        reject(repo, "merge", "folder", "file/directory collision");
        Files.delete(root.resolve("node"));
        put(root, "node/nested", "new");
        repo.add("node/nested");
        reject(repo, "commit", "collision", "file/directory collision");
        repo.add(".");
        repo.createBranch("also-folder");
        repo.unstage(".");
        Files.delete(root.resolve("node/nested"));
        Files.delete(root.resolve("node"));
        commitFile(repo, "node", "edited blob", "edit blob");
        repo.checkout("also-folder");
        Files.delete(root.resolve("node"));
        put(root, "node/nested", "replacement");
        repo.add(".");
        repo.commit("replace with directory", AUTHOR);
        reject(repo, "merge", "remove", "file/directory collision");
    }

    private static void undoAndFailures(Path root) throws IOException {
        Repository repo = repository(root);
        commitFile(repo, "file", "before", "base");
        repo.createBranch("side");
        repo.checkout("side");
        commitFile(repo, "file", "after", "after");
        repo.checkout("main");
        repo.checkout("side");
        put(root, "file", "different");
        reject(repo, "undo", "", "working file changed");
        put(root, "file", "after");
        repo.undo();
        put(root, "file", "different");
        reject(repo, "redo", "", "working file changed");
        put(root, "file", "before");
        untouched(repo, "checkout", "main");
        check(repo.history().redoCount() == 1, "no-op preserves redo stack");
        repo.createBranch("new");
        reject(repo, "redo", "", "nothing");
        repo.undo();
        repo.redo();

        Path state = root.resolve(".mvcs/state.txt");
        Path displaced = root.resolve(".mvcs/displaced");
        Path objects = root.resolve(".mvcs/objects.txt");
        Files.write(objects, "bl".getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND);
        repo = Repository.open(root);
        Files.move(state, displaced);
        Files.createDirectory(state);
        put(root, ".mvcs/state.txt/keep", "obstruction");
        reject(repo, "checkout", "side", "cannot save state");
        reject(repo, "merge", "side", "cannot save state");
        reject(repo, "undo", "", "cannot save state");
        reject(repo, "branch", "bad-save", "cannot save state");
        put(root, "newfile", "new content");
        reject(repo, "add", "newfile", "cannot save state");
        check(repo.entry("newfile") == null && repo.head().equals("main"), "failed save rolls back live metadata");
        remove(state);
        Files.move(displaced, state);
        repo = Repository.open(root);
        repo.add("newfile");
        check(Files.readAllBytes(objects)[(int) Files.size(objects) - 1] == '\n', "next write clears incomplete tail");
        Files.move(state, displaced);
        Files.createDirectory(state);
        reject(repo, "unstage", ".", "cannot save state");
        reject(repo, "commit", "failed commit", "cannot save state");
        remove(state);
        Files.move(displaced, state);
        repo.commit("retry commit", AUTHOR);
        check(Repository.open(root).headCommit().message.equals("retry commit"), "usable after refusing a commit");
    }

    private static void workspaceRollback(Path root) throws IOException {
        Files.createDirectory(root);
        ObjectStore store = new ObjectStore(root.resolve("objects"));
        Workspace workspace = new Workspace(root, store);
        put(root, "nest/old", "before");
        String beforeId = store.put("blob", "before".getBytes(StandardCharsets.UTF_8));
        String afterId = store.put("blob", "after".getBytes(StandardCharsets.UTF_8));
        DynamicArray<FileChange> changes = new DynamicArray<>();
        changes.add(new FileChange("nest/old", beforeId, null));
        changes.add(new FileChange("new/first", null, afterId));
        changes.add(new FileChange("absent/" + "x".repeat(300), null, afterId));
        Snapshot before = Snapshot.read(root, true);
        try {
            workspace.apply(changes);
            throw new AssertionError("filesystem must reject oversized filename");
        } catch (VcsException e) {
            check(e.getMessage().contains("cannot update workspace"), e.getMessage());
        }
        before.compare(Snapshot.read(root, true), "mid-apply filesystem failure");
    }

    private static void malformed(Path root) throws IOException {
        Repository repo = repository(root);
        commitFile(repo, "file", "hello", "initial");
        Path state = root.resolve(".mvcs/state.txt");
        byte[] original = Files.readAllBytes(state);
        for (String line : new String[] {"unknown entry", "entry ../x -", "undo", "fileDelta x - -", "branch HEAD -"}) {
            Files.write(state, original);
            Files.writeString(state, line + "\n", StandardOpenOption.APPEND);
            rejectOpen(root, "line ");
        }
        Files.write(state, original);
        Files.write(state, new byte[] {(byte) 0xff}, StandardOpenOption.APPEND);
        rejectOpen(root, "line ");
        Files.write(state, original);
        check(Repository.open(root).headCommit() != null, "valid state after malformed variants");
    }

    // Replay external edits between history entries, since only repository commands are undoable.
    private static void randomSequences(Path root) throws IOException {
        Files.createDirectory(root);
        Random random = new Random(0x6d766373L);
        int[] successes = new int[7];
        String[] files = {"a", "b", "c", "d"};
        for (int sequence = 0; sequence < 120; sequence++) {
            Path dir = root.resolve("s" + sequence);
            repository(dir);
            ArrayList<Step> steps = new ArrayList<>();
            randomBranches(dir, random, steps, successes);
            for (int i = 0; i < 30; i++) {
                Repository repo = Repository.open(dir);
                int kind = random.nextInt(successes.length);
                String command = new String[] {"add", "unstage", "commit", "checkout", "branch", "delete-force", "merge"}[kind];
                String[] names = repo.branches();
                String arg = names[random.nextInt(names.length)];
                if (kind == 0) {
                    String path = files[random.nextInt(files.length)];
                    if (random.nextInt(4) == 0) Files.deleteIfExists(dir.resolve(path));
                    else put(dir, path, "value " + random.nextInt(8) + "\n");
                    arg = random.nextBoolean() ? "." : path;
                } else if (kind == 1) arg = random.nextBoolean() ? "." : files[random.nextInt(files.length)];
                else if (kind == 2) arg = "commit " + i;
                else if (kind == 4) arg = "branch-" + random.nextInt(6);
                randomStep(dir, steps, successes, kind, command, arg);
            }

            Logical finalState = new Logical(Repository.open(dir));
            for (int i = steps.size() - 1; i >= 0; i--) {
                Step step = steps.get(i);
                step.after.files.restore(dir);
                Repository repo = Repository.open(dir);
                step.after.compare(new Logical(repo), "before undo " + sequence + "/" + i);
                repo.undo();
                step.before.compare(new Logical(Repository.open(dir)), "after undo " + sequence + "/" + i);
            }
            reject(Repository.open(dir), "undo", "", "nothing");
            for (int i = 0; i < steps.size(); i++) {
                Step step = steps.get(i);
                step.before.files.restore(dir);
                Repository repo = Repository.open(dir);
                step.before.compare(new Logical(repo), "before redo " + sequence + "/" + i);
                repo.redo();
                step.after.compare(new Logical(Repository.open(dir)), "after redo " + sequence + "/" + i);
            }
            finalState.files.restore(dir);
            finalState.compare(new Logical(Repository.open(dir)), "final random state " + sequence);
            reject(Repository.open(dir), "redo", "", "nothing");
        }
        for (int count : successes) check(count > 25, "random coverage for every operation " + Arrays.toString(successes));
    }

    private static void randomBranches(Path dir, Random random, ArrayList<Step> steps, int[] successes)
            throws IOException {
        put(dir, "a", "base " + random.nextInt());
        randomStep(dir, steps, successes, 0, "add", ".");
        randomStep(dir, steps, successes, 2, "commit", "base");
        randomStep(dir, steps, successes, 4, "branch", "fork");
        randomStep(dir, steps, successes, 3, "checkout", "fork");
        put(dir, "b", "side " + random.nextInt());
        randomStep(dir, steps, successes, 0, "add", "b");
        randomStep(dir, steps, successes, 2, "commit", "side");
        randomStep(dir, steps, successes, 3, "checkout", "main");
        if (random.nextBoolean()) {
            put(dir, "c", "main " + random.nextInt());
            randomStep(dir, steps, successes, 0, "add", "c");
            randomStep(dir, steps, successes, 2, "commit", "main");
        }
        randomStep(dir, steps, successes, 6, "merge", "fork");
    }

    private static void randomStep(Path dir, ArrayList<Step> steps, int[] successes,
            int kind, String command, String arg) throws IOException {
        Repository repo = Repository.open(dir);
        Logical before = new Logical(repo);
        Snapshot physical = Snapshot.read(dir, true);
        int count = repo.history().undoCount();
        try {
            command(repo, command, arg);
        } catch (VcsException e) {
            physical.compare(Snapshot.read(dir, true), "failed random " + command);
            return;
        }
        if (repo.history().undoCount() == count) {
            physical.compare(Snapshot.read(dir, true), "no-op random " + command);
            return;
        }
        successes[kind]++;
        Repository reopened = Repository.open(dir);
        check(reopened.history().undoCount() == count + 1, "recorded exactly one operation");
        steps.add(new Step(before, new Logical(reopened)));
    }

    private static final class Step {
        final Logical before;
        final Logical after;

        Step(Logical before, Logical after) {
            this.before = before;
            this.after = after;
        }
    }

    private static final class Logical {
        final String head;
        final String commit;
        final TreeMap<String, String> branches = new TreeMap<>();
        final TreeMap<String, String> markings = new TreeMap<>();
        final Snapshot files;

        Logical(Repository repo) throws IOException {
            head = repo.head();
            Commit current = repo.headCommit();
            commit = current == null ? "" : current.id;
            for (String name : repo.branches()) branches.put(name, repo.branchId(name));
            for (String path : repo.indexedPaths()) {
                IndexEntry entry = repo.entry(path);
                markings.put(path, entry.headId + " " + entry.stagedId + " " + entry.stagedDelete);
            }
            files = Snapshot.read(repo.root(), false);
        }

        void compare(Logical actual, String context) {
            check(head.equals(actual.head) && commit.equals(actual.commit), context + " HEAD");
            check(branches.equals(actual.branches), context + " branches");
            check(markings.equals(actual.markings), context + " markings");
            files.compare(actual.files, context + " working files");
        }
    }

    private static final class Snapshot {
        final TreeMap<String, byte[]> nodes = new TreeMap<>();

        static Snapshot read(Path root, boolean metadata) throws IOException {
            Snapshot result = new Snapshot();
            result.scan(root, "", metadata);
            return result;
        }

        private void scan(Path at, String prefix, boolean metadata) throws IOException {
            for (File file : children(at)) {
                String name = prefix + file.getName();
                Path path = file.toPath();
                if (!metadata && name.equals(".mvcs")) continue;
                if (Files.isSymbolicLink(path)) {
                    nodes.put(name + " [link]", Files.readSymbolicLink(path).toString().getBytes(StandardCharsets.UTF_8));
                } else if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    if (metadata) nodes.put(name + "/", new byte[0]);
                    scan(path, name + "/", metadata);
                } else nodes.put(name, Files.readAllBytes(path));
            }
        }

        void compare(Snapshot actual, String context) {
            check(nodes.keySet().equals(actual.nodes.keySet()), context + " directory shape");
            for (String path : nodes.keySet()) {
                check(Arrays.equals(nodes.get(path), actual.nodes.get(path)), context + " bytes of " + path);
            }
        }

        void restore(Path root) throws IOException {
            Snapshot current = read(root, false);
            for (String path : current.nodes.keySet()) {
                if (!nodes.containsKey(path)) Files.delete(root.resolve(path));
            }
            for (Map.Entry<String, byte[]> node : nodes.entrySet()) {
                if (!Arrays.equals(current.nodes.get(node.getKey()), node.getValue())) {
                    Files.write(root.resolve(node.getKey()), node.getValue());
                }
            }
        }
    }

    private static void command(Repository repo, String command, String arg) {
        switch (command) {
            case "init": Repository.init(repo.root()); break;
            case "add": repo.add(arg); break;
            case "unstage": repo.unstage(arg); break;
            case "commit": repo.commit(arg, AUTHOR); break;
            case "status": repo.status(); break;
            case "branch": repo.createBranch(arg); break;
            case "delete": repo.deleteBranch(arg, false); break;
            case "delete-force": repo.deleteBranch(arg, true); break;
            case "checkout": repo.checkout(arg); break;
            case "resolve": repo.resolve(arg); break;
            case "merge": repo.merge(arg, OURS, AUTHOR); break;
            case "merge-null": repo.merge(arg, null, AUTHOR); break;
            case "merge-abort": repo.merge(arg, new ConflictResolver() {
                public String[] resolveLines(String path, MergeChunk chunk) { throw new VcsException("abort"); }
                public int resolveDelete(String path, boolean oursDeleted) { throw new VcsException("abort"); }
            }, AUTHOR); break;
            case "merge-late-abort": repo.merge(arg, new ConflictResolver() {
                public String[] resolveLines(String path, MergeChunk chunk) {
                    if (path.equals("story")) return new String[] {"a newly resolved line\n"};
                    throw new VcsException("late abort");
                }
                public int resolveDelete(String path, boolean oursDeleted) { return 1; }
            }, AUTHOR); break;
            case "merge-invalid-choice": repo.merge(arg, new ConflictResolver() {
                public String[] resolveLines(String path, MergeChunk chunk) { return null; }
                public int resolveDelete(String path, boolean oursDeleted) { return 3; }
            }, AUTHOR); break;
            case "undo": repo.undo(); break;
            case "redo": repo.redo(); break;
            default: throw new AssertionError("unknown test command " + command);
        }
    }

    private static void reject(Repository repo, String command, String arg, String reason) throws IOException {
        Snapshot before = Snapshot.read(repo.root(), true);
        Logical logical = new Logical(repo);
        int undo = repo.history().undoCount();
        int redo = repo.history().redoCount();
        try {
            command(repo, command, arg);
            throw new AssertionError("expected refusal for " + command + " " + arg);
        } catch (VcsException e) {
            check(e.getMessage().contains(reason), command + " expected " + reason + ", got " + e.getMessage());
        }
        before.compare(Snapshot.read(repo.root(), true), "refusal " + command);
        logical.compare(new Logical(repo), "live state after refusal " + command);
        check(undo == repo.history().undoCount() && redo == repo.history().redoCount(), "history after refusal");
    }

    private static void untouched(Repository repo, String command, String arg) throws IOException {
        Snapshot before = Snapshot.read(repo.root(), true);
        command(repo, command, arg);
        before.compare(Snapshot.read(repo.root(), true), "no-op " + command);
    }

    private static void rejectOpen(Path root, String reason) throws IOException {
        Snapshot before = Snapshot.read(root, true);
        try {
            Repository.open(root);
            throw new AssertionError("expected open to fail");
        } catch (VcsException e) {
            check(e.getMessage().contains(reason), e.getMessage());
        }
        before.compare(Snapshot.read(root, true), "open refusal");
    }

    private static Repository repository(Path root) throws IOException {
        Files.createDirectory(root);
        return Repository.init(root);
    }

    private static Commit commitFile(Repository repo, String path, String text, String message) throws IOException {
        put(repo.root(), path, text);
        repo.add(path);
        return repo.commit(message, AUTHOR);
    }

    private static void put(Path root, String file, String text) throws IOException {
        Path path = root.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }

    private static File[] children(Path path) throws IOException {
        File[] files = path.toFile().listFiles();
        if (files == null) throw new IOException("cannot list " + path);
        return files;
    }

    private static void remove(Path path) throws IOException {
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            for (File file : children(path)) remove(file.toPath());
        }
        Files.delete(path);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

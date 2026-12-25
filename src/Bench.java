import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

// Times fixed workloads and reports the median of the measured trials after a warm-up.
public final class Bench {
    private static final int REPEATS = 5;
    private static final int WARM_UP = 3;
    private static final int WARM_UP_SMALL = 20;
    private static final int ANCESTOR_QUERIES = 32;
    private static final int[] DEFAULT_SIZES = {1000, 10000, 100000};
    private static final int[] SHUFFLED_SIZES = {1000, 2000, 4000, 8000};
    private static final String FILE = "lines.txt";
    private static volatile Object result;
    private final StringBuilder csv = new StringBuilder("operation,size,median_ms,visited\n");
    private final PrintStream quiet = new PrintStream(OutputStream.nullOutputStream());
    private long seed = 42;

    public static void main(String[] args) {
        try {
            new Bench().run(args);
        } catch (IOException | RuntimeException e) {
            System.err.println("error: " + e.getMessage());
            System.exit(1);
        }
    }

    private void run(String[] args) throws IOException {
        int[] sizes = new int[args.length];
        int count = 0;
        Path csvFile = null;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--csv")) {
                if (csvFile != null || ++i == args.length || args[i].startsWith("--") || args[i].isEmpty()) {
                    throw usage();
                }
                csvFile = Path.of(args[i]);
            } else {
                sizes[count++] = parseSize(args[i]);
            }
        }
        if (count == 0) {
            sizes = DEFAULT_SIZES;
            count = sizes.length;
        }

        Path root = Files.createTempDirectory("mvcs-bench-");
        try {
            System.out.format("%-26s %10s %13s %10s%n", "Operation", "Size", "Median (ms)", "Visited");
            for (int i = 0; i < count; i++) {
                int size = sizes[i];
                hashMap(size);
                diffAndMerge(size);
                graphAndHistory(root.resolve("graph"), size);
                workspace(root.resolve("flat"), size, false);
                workspace(root.resolve("nested"), size, true);
            }
            storage(root.resolve("storage"));
            seed = 42;
            for (int size : SHUFFLED_SIZES) shuffledDiff(size);
        } finally {
            quiet.close();
            remove(root.toFile());
        }
        if (csvFile == null) System.out.print(csv);
        else try (BufferedWriter writer = Files.newBufferedWriter(csvFile)) {
            writer.write(csv.toString());
        }
    }

    private static int parseSize(String value) {
        try {
            int size = Integer.parseInt(value);
            if (size > 0) return size;
        } catch (NumberFormatException e) {
            throw usage();
        }
        throw usage();
    }

    private static VcsException usage() {
        return new VcsException("Usage: Bench [sizes] [--csv FILE] (sizes must be positive integers)");
    }

    private abstract static class Trial {
        void prepare(int trial) throws IOException {}
        abstract void run() throws IOException;
        int visited() { return -1; }
    }

    private void measure(String operation, int size, Trial trial) throws IOException {
        measure(operation, size, 1, trial);
    }

    private void measure(String operation, int size, int operations, Trial trial) throws IOException {
        long[] times = new long[REPEATS];
        int visited = -1;
        int warmUp = size <= 10000 ? WARM_UP_SMALL : WARM_UP;
        for (int i = 0; i < warmUp + REPEATS; i++) {
            trial.prepare(i);
            long start = System.nanoTime();
            trial.run();
            long elapsed = System.nanoTime() - start;
            if (i >= warmUp) times[i - warmUp] = elapsed;
            visited = trial.visited();
        }
        long median = median(times);
        String time = BigDecimal.valueOf(Math.round((double) median / operations), 6).toPlainString();
        String visits = visited < 0 ? "" : Integer.toString(visited);
        System.out.format("%-26s %10d %13s %10s%n", operation, size, time, visits);
        csv.append(operation).append(',').append(size).append(',').append(time).append(',').append(visits).append('\n');
    }

    private static long median(long[] times) {
        for (int i = 1; i < times.length; i++) {
            for (int j = i; j > 0 && times[j] < times[j - 1]; j--) {
                long swap = times[j];
                times[j] = times[j - 1];
                times[j - 1] = swap;
            }
        }
        return times[times.length / 2];
    }

    private void hashMap(int size) throws IOException {
        String[] keys = new String[size];
        for (int i = 0; i < size; i++) keys[i] = "key-" + nextRandom() + "-" + i;
        HashMap<Integer> map = new HashMap<>();
        measure("hash map put", size, new Trial() {
            void prepare(int trial) { map.clear(); }
            void run() {
                for (String key : keys) map.put(key, 1);
                result = map;
            }
        });
        measure("hash map get", size, new Trial() {
            void run() {
                int sum = 0;
                for (String key : keys) sum += map.get(key);
                result = sum;
            }
        });
    }

    private void diffAndMerge(int size) throws IOException {
        String[] base = lines("line ", size);
        String[] ours = base.clone();
        ours[size / 3] = "ours\n";
        String[] theirs = base.clone();
        theirs[size - 1] = "theirs\n";
        String[] different = lines("different ", size);
        measure("diff few changes", size, new Trial() {
            void run() { result = Diff.script(base, ours); }
        });
        measure("diff all different", size, new Trial() {
            void run() { result = Diff.script(base, different); }
        });
        measure("merge3", size, new Trial() {
            void run() { result = Merge3.merge(base, ours, theirs); }
        });
    }

    private void shuffledDiff(int size) throws IOException {
        String[] original = lines("line ", size);
        String[] shuffled = original.clone();
        for (int i = size - 1; i > 0; i--) {
            int other = (int) (nextRandom() % (i + 1));
            String line = shuffled[i];
            shuffled[i] = shuffled[other];
            shuffled[other] = line;
        }
        measure("diff shuffled", size, new Trial() {
            void run() { result = Diff.script(original, shuffled); }
        });
    }

    private static String[] lines(String prefix, int size) {
        String[] lines = new String[size];
        for (int i = 0; i < size; i++) lines[i] = prefix + i + "\n";
        return lines;
    }

    private long nextRandom() {
        seed = seed * 6364136223846793005L + 1;
        return seed >>> 32;
    }

    private void workspace(Path root, int size, boolean nested) throws IOException {
        Files.createDirectory(root);
        try {
            workspaceTrials(root, size, nested);
        } finally {
            remove(root.toFile());
        }
    }

    private void workspaceTrials(Path root, int size, boolean nested) throws IOException {
        String[] paths = new String[size];
        FileTime originalTime = FileTime.fromMillis(1_000_000);
        for (int i = 0; i < size; i++) {
            String parent = nested ? "group-" + (i / 1000) + "/section-" + (i / 25 % 40) + "/" : "";
            paths[i] = parent + "file-" + i;
            Path path = root.resolve(paths[i]);
            if (nested && i % 25 == 0) Files.createDirectories(path.getParent());
            Files.writeString(path, "original\n");
            Files.setLastModifiedTime(path, originalTime);
        }
        Repository initial = Repository.init(root);
        if (!nested) {
            measure("add", size, new Trial() {
                void prepare(int trial) { if (trial != 0) initial.undo(); }
                void run() { result = initial.add("."); }
            });
        } else {
            initial.add(".");
        }
        initial.commit("Initial files", "Bench");
        clearHistory(root);
        Repository repo = Repository.open(root);
        if (!nested) {
            measure("status cold", size, new Trial() {
                void prepare(int trial) throws IOException {
                    FileTime time = FileTime.fromMillis(2_000_000L + 2_000L * trial);
                    for (String path : paths) Files.setLastModifiedTime(root.resolve(path), time);
                }
                void run() { result = repo.status(); }
            });
            measure("status warm", size, new Trial() {
                void run() { result = repo.status(); }
            });
            measure("state load", size, new Trial() {
                void run() { result = StateFile.load(root); }
            });
        }
        measure(nested ? "commit one file (nested)" : "commit one file (flat)", size, new Trial() {
            void prepare(int trial) throws IOException {
                Files.writeString(root.resolve(paths[0]), "change " + trial + "\n");
                repo.add(paths[0]);
            }
            void run() { result = repo.commit("Change one file", "Bench"); }
        });
    }

    private static void clearHistory(Path root) {
        StateFile state = StateFile.load(root);
        state.history = new History(null, null);
        state.save();
    }

    private void graphAndHistory(Path root, int size) throws IOException {
        Files.createDirectory(root);
        try {
            graphTrials(root, size, historyFixture(root, size));
        } finally {
            remove(root.toFile());
        }
    }

    // Populate the history outside the measurements without rewriting state for every commit.
    private static Commit[] historyFixture(Path root, int size) throws IOException {
        Repository initial = Repository.init(root);
        ObjectStore store = initial.objects();
        CommitGraph graph = new CommitGraph(store);
        String[] original = lines("line ", size);
        String[] changed = original.clone();
        changed[size / 2] = "changed\n";
        String oldBlob = store.put("blob", Lines.join(original));
        String newBlob = store.put("blob", Lines.join(changed));
        String oldTree = oneFileTree(store, oldBlob);
        String newTree = oneFileTree(store, newBlob);
        Commit first = graph.add(oldTree, new Commit[0], "Bench", 0, "Start");
        Commit left = first;
        Commit right = first;
        for (int i = 1; i <= size; i++) {
            if (i % 2 == 1) {
                left = graph.add(i + 2 > size ? newTree : oldTree, new Commit[] {left}, "Bench", i, "Left");
            } else {
                right = graph.add(oldTree, new Commit[] {right}, "Bench", i, "Right");
            }
        }
        if (right == first) right = graph.add(oldTree, new Commit[] {first}, "Bench", 2, "Right");
        Commit leftSide = graph.add(oldTree, new Commit[] {first}, "Bench", 1, "Left side branch");
        Commit rightSide = graph.add(oldTree, new Commit[] {first}, "Bench", 2, "Right side branch");
        Commit leftMerge = graph.add(newTree, new Commit[] {left, leftSide}, "Bench", size + 1L, "Merge left side");
        Commit rightMerge = graph.add(oldTree, new Commit[] {right, rightSide}, "Bench", size + 2L, "Merge right side");
        store.flush();
        StateFile state = StateFile.load(root);
        state.branches.put("main", left.id);
        state.branches.put("side", right.id);
        IndexEntry entry = new IndexEntry(FILE);
        entry.headId = newBlob;
        state.index.put(entry);
        state.save();
        Files.write(root.resolve(FILE), Lines.join(changed));
        return new Commit[] {first, left, right, leftMerge, rightMerge};
    }

    private static String oneFileTree(ObjectStore store, String blob) {
        return store.put("tree", Trees.serialize(new TreeEntry[] {new TreeEntry("blob", blob, FILE)}));
    }

    private void graphTrials(Path root, int size, Commit[] commits) throws IOException {
        Commit left = commits[1];
        Commit first = CommitGraph.atDepth(left, left.depth / 3);
        Commit right = commits[2];
        measure("isAncestor jump", size, ANCESTOR_QUERIES, new Trial() {
            void run() {
                for (int i = 0; i < ANCESTOR_QUERIES; i++) result = CommitGraph.isAncestor(first, left);
            }
            int visited() { return CommitGraph.lastVisited; }
        });
        measure("isAncestor plain walk", size, ANCESTOR_QUERIES, new Trial() {
            void run() {
                for (int i = 0; i < ANCESTOR_QUERIES; i++) result = plainAncestor(first, left);
            }
            int visited() { return left.depth - first.depth + 1; }
        });
        measure("commonAncestor linear", size, new Trial() {
            void run() { result = CommitGraph.commonAncestor(left, right); }
            int visited() { return CommitGraph.lastVisited; }
        });
        measure("commonAncestor merges", size, new Trial() {
            void run() { result = CommitGraph.commonAncestor(commits[3], commits[4]); }
            int visited() { return CommitGraph.lastVisited; }
        });

        measure("open repository", size, new Trial() {
            void run() { result = Repository.open(root); }
        });
        Repository repo = Repository.open(root);
        LogPrinter.Options options = new LogPrinter.Options(new Arguments(new String[] {"log", "--all", "--oneline"}));
        measure("log", size, new Trial() {
            void run() { LogPrinter.print(repo, root, options, quiet); }
        });
        measure("blame", size, new Trial() {
            void run() { Blame.print(repo, FILE, null, quiet); }
        });
        measure("checkout", size, new Trial() {
            void prepare(int trial) { if (trial != 0) repo.checkout("main"); }
            void run() { repo.checkout("side"); }
        });
        measure("undo + redo", size, new Trial() {
            void run() { repo.undo(); repo.redo(); }
        });
    }

    private static boolean plainAncestor(Commit ancestor, Commit commit) {
        while (commit != ancestor && commit.parents.length != 0) commit = commit.parents[0];
        return commit == ancestor;
    }

    // Compares objects.txt with the size of keeping a full copy of every file in every version.
    private void storage(Path root) throws IOException {
        int files = 1000;
        int versions = 100;
        int directories = 20;
        Files.createDirectory(root);
        Repository repo = Repository.init(root);
        String text = new String(Lines.join(lines("some text in line ", 50)));
        for (int i = 0; i < files; i++) {
            Path file = root.resolve("dir-" + (i % directories) + "/file-" + i);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "file " + i + "\n" + text);
        }
        repo.add(".");
        repo.commit("Version 1", "Bench");
        long full = 0;
        for (int version = 1; version <= versions; version++) {
            if (version > 1) {
                String path = "dir-" + (version % directories) + "/file-" + version;
                Files.writeString(root.resolve(path), "version " + version + "\n" + text);
                repo.add(path);
                repo.commit("Version " + version, "Bench");
            }
            for (int i = 0; i < files; i++) full += Files.size(root.resolve("dir-" + (i % directories) + "/file-" + i));
        }
        long used = Files.size(root.resolve(".mvcs/objects.txt"));
        System.out.println("storage: " + files + " files, " + versions + " versions, 1 file changed per version");
        System.out.println("  full copies " + full + " bytes, objects.txt " + used + " bytes");
        csv.append("storage full copies bytes,").append(versions).append(',').append(full).append(",\n");
        csv.append("storage objects.txt bytes,").append(versions).append(',').append(used).append(",\n");
    }

    private static void remove(File file) throws IOException {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) remove(child);
        }
        Files.delete(file.toPath());
    }
}

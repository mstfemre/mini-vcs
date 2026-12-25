import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Random;

// Runs the Part A checks without a test framework.
public class TestAlgorithms {
    private static final String[] ALPHABET = {"a\n", "b\n", "c\n", "d\n"};

    public static void main(String[] args) {
        try {
            testStructures();
            testLines();
            testSha256();
            testDiff();
            testMerge();
            testLargeDiffs();
            System.out.println("All Part A tests passed.");
        } catch (AssertionError | Exception failure) {
            System.err.println("Test failed: " + failure);
            System.exit(1);
        }
    }

    private static void testStructures() {
        HashMap<Integer> map = new HashMap<>();
        map.put("Aa", null);
        map.put("BB", 2);
        for (int index = 0; index < 100; index++) {
            map.put("key" + index, index);
        }
        check(map.size() == 102 && map.keys().length == 102, "Map size after growing");
        for (int index = 0; index < 100; index++) {
            check(map.get("key" + index) == index, "Map lookup after growing");
        }
        check(map.containsKey("Aa") && map.get("Aa") == null, "Map entry with null value");
        check(map.remove("BB") == 2 && map.containsKey("Aa"), "Removal from a collision chain");
        map.put("Aa", 3);
        check(map.size() == 101 && map.get("Aa") == 3, "Replacement in map");
        map.clear();
        check(map.keys().length == 0 && !map.containsKey("Aa"), "Cleared map");

        DynamicArray<String> array = new DynamicArray<>();
        Stack<Integer> stack = new Stack<>();
        MaxHeap<Integer> heap = new MaxHeap<>(new Order<Integer>() {
            public boolean before(Integer a, Integer b) {
                return a < b;
            }
        });
        for (int index = 0; index < 100; index++) {
            array.add("value" + index);
            stack.push(index);
            heap.add((index * 37) % 100);
        }
        array.set(99, "last");
        check(array.removeLast().equals("last") && array.get(0).equals("value0"), "Dynamic array contents");
        array.clear();
        check(stack.size() == 100 && stack.get(2) == 97 && stack.peek() == 99, "Stack contents");
        check(stack.pop() == 99 && stack.peek() == 98, "Stack pop");
        stack.clear();
        check(stack.isEmpty() && stack.size() == 0, "Cleared stack");
        check(heap.size() == 100, "Heap size");
        for (int value = 99; value >= 0; value--) {
            check(heap.poll() == value, "Heap polling order");
        }
        check(heap.isEmpty() && heap.poll() == null, "Empty heap");

        String first = new String("equal");
        String second = new String("equal");
        String[] words = {"z", first, "a", second};
        Sorter.sort(words);
        check(words[0].equals("a") && words[1] == first && words[2] == second && words[3].equals("z"),
                "Stable string sorting");
    }

    private static void testLines() {
        byte[] data = "xxİ\r\n\nlastyy".getBytes(StandardCharsets.UTF_8);
        String[] lines = Lines.split(data, 2, data.length - 4);
        check(Arrays.equals(lines, new String[] {"İ\r\n", "\n", "last"}), "UTF-8 line splitting");
        check(Arrays.equals(Lines.join(lines), Arrays.copyOfRange(data, 2, data.length - 2)), "Line joining");
        check(Lines.split(data, 2, 0).length == 0, "Empty line slice");
        check(Arrays.equals(Lines.split(new byte[] {'\n'}, 0, 1), new String[] {"\n"}), "Trailing newline");
    }

    private static void testSha256() throws Exception {
        Random random = new Random(256);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] data = new byte[(1 << 20) + 11];
        byte[] empty = new byte[0];
        random.nextBytes(data);
        for (int length = 0; length <= 300; length++) {
            checkHash(digest, empty, data, 0, length);
            byte[] prefix = new byte[length];
            random.nextBytes(prefix);
            checkHash(digest, prefix, data, 7, length);
            checkHash(digest, prefix, data, data.length, 0);
        }
        checkHash(digest, empty, data, 5, 1 << 20);
        byte[] prefix = new byte[79];
        random.nextBytes(prefix);
        checkHash(digest, prefix, data, 5, 1 << 20);
    }

    private static void checkHash(MessageDigest digest, byte[] prefix, byte[] data, int offset, int length) {
        digest.update(prefix);
        digest.update(data, offset, length);
        String expected = HexFormat.of().formatHex(digest.digest());
        String actual = Sha256.hex(prefix, data, offset, length);
        check(expected.equals(actual), "SHA-256 with prefix length " + prefix.length + " and data length " + length);
    }

    private static void testDiff() {
        Random random = new Random(1201);
        for (int trial = 0; trial < 12_000; trial++) {
            String[] a = randomLines(random, random.nextInt(21));
            String[] b = randomLines(random, random.nextInt(21));
            int expected = lcsLength(a, b);
            int actual = countMatches(a, b, Diff.match(a, b));
            check(actual == expected, "LCS length " + actual + ", expected " + expected + " for "
                    + Arrays.toString(a) + " and " + Arrays.toString(b));
        }

        DynamicArray<DiffLine> script = Diff.script(
                new String[] {"start", "old1", "old2", "end", "old3"},
                new String[] {"start", "new1", "end", "new2", "new3"});
        check(script.size() == 8, "Edit script size");
        checkLine(script.get(0), ' ', 1, 1, "start");
        checkLine(script.get(1), '-', 2, 0, "old1");
        checkLine(script.get(2), '-', 3, 0, "old2");
        checkLine(script.get(3), '+', 0, 2, "new1");
        checkLine(script.get(4), ' ', 4, 3, "end");
        checkLine(script.get(5), '-', 5, 0, "old3");
        checkLine(script.get(6), '+', 0, 4, "new2");
        checkLine(script.get(7), '+', 0, 5, "new3");
    }

    private static String[] randomLines(Random random, int length) {
        String[] lines = new String[length];
        for (int index = 0; index < lines.length; index++) {
            lines[index] = ALPHABET[random.nextInt(ALPHABET.length)];
        }
        return lines;
    }

    // Build the reference LCS table from the prefixes of each sequence.
    private static int lcsLength(String[] a, String[] b) {
        int[][] lengths = new int[a.length + 1][b.length + 1];
        for (int i = 1; i <= a.length; i++) {
            for (int j = 1; j <= b.length; j++) {
                if (a[i - 1].equals(b[j - 1])) {
                    lengths[i][j] = lengths[i - 1][j - 1] + 1;
                } else {
                    lengths[i][j] = Math.max(lengths[i - 1][j], lengths[i][j - 1]);
                }
            }
        }
        return lengths[a.length][b.length];
    }

    private static int countMatches(String[] a, String[] b, int[] matches) {
        check(matches.length == a.length, "Match array length");
        int previous = -1;
        int count = 0;
        for (int i = 0; i < matches.length; i++) {
            int j = matches[i];
            if (j != -1) {
                check(j > previous && j < b.length, "Match bounds or ordering");
                check(a[i].equals(b[j]), "Matched lines differ");
                previous = j;
                count++;
            }
        }
        return count;
    }

    private static void checkLine(DiffLine line, char type, int oldNo, int newNo, String text) {
        check(line.type == type && line.oldNo == oldNo && line.newNo == newNo && line.text.equals(text),
                "Unexpected edit script entry for " + text);
    }

    private static void testMerge() {
        Random random = new Random(312);
        for (int trial = 0; trial < 4_000; trial++) {
            String[] base = randomLines(random, random.nextInt(17));
            String[] changed = randomLines(random, random.nextInt(17));
            checkMerged(Merge3.merge(base, base.clone(), changed), changed);
            checkMerged(Merge3.merge(base, changed, base.clone()), changed);
            checkMerged(Merge3.merge(base, changed, changed.clone()), changed);
        }

        String[] base = {"first", "stable", "last"};
        checkMerged(Merge3.merge(base,
                        new String[] {"our first", "stable", "last"},
                        new String[] {"first", "stable", "their last"}),
                new String[] {"our first", "stable", "their last"});

        DynamicArray<MergeChunk> insertion = Merge3.merge(new String[] {"stable"},
                new String[] {"ours", "stable"}, new String[] {"theirs", "stable"});
        check(insertion.size() == 2 && !insertion.get(1).conflict
                && Arrays.equals(insertion.get(1).merged, new String[] {"stable"}), "Stable suffix after conflict");
        checkConflict(insertion.get(0), new String[0], new String[] {"ours"}, new String[] {"theirs"});

        DynamicArray<MergeChunk> replacement = Merge3.merge(new String[] {"old"},
                new String[0], new String[] {"replacement"});
        check(replacement.size() == 1, "Single conflict for deletion and replacement");
        checkConflict(replacement.get(0), new String[] {"old"}, new String[0], new String[] {"replacement"});
    }

    private static void checkMerged(DynamicArray<MergeChunk> chunks, String[] expected) {
        int position = 0;
        for (int index = 0; index < chunks.size(); index++) {
            MergeChunk chunk = chunks.get(index);
            check(!chunk.conflict, "Unexpected merge conflict");
            for (String line : chunk.merged) {
                check(position < expected.length && line.equals(expected[position]), "Unexpected merged line");
                position++;
            }
        }
        check(position == expected.length, "Merged line count");
    }

    private static void checkConflict(MergeChunk chunk, String[] base, String[] ours, String[] theirs) {
        check(chunk.conflict && Arrays.equals(chunk.base, base) && Arrays.equals(chunk.ours, ours)
                && Arrays.equals(chunk.theirs, theirs), "Unexpected conflict contents");
    }

    private static void testLargeDiffs() {
        int size = 100_000;
        String[] base = new String[size];
        String[] different = new String[size];
        for (int index = 0; index < size; index++) {
            base[index] = "original line " + index + "\n";
            different[index] = "unrelated line " + index + "\n";
        }
        String[] changed = base.clone();
        changed[17] = "first change\n";
        changed[50_000] = base[50_001];
        changed[50_001] = base[50_000];
        changed[67_000] = "second change\n";
        changed[99_990] = "last change\n";
        checkLargeDiff(base, changed, size - 4, "few changes");
        checkLargeDiff(base, different, 0, "different lines");
    }

    private static void checkLargeDiff(String[] a, String[] b, int expected, String label) {
        long start = System.nanoTime();
        int[] matches = Diff.match(a, b);
        long elapsed = System.nanoTime() - start;
        check(countMatches(a, b, matches) == expected, "100k-line LCS for " + label);
        check(elapsed < 2_000_000_000L, "100k-line diff exceeded two seconds for " + label);
        System.out.printf(Locale.ROOT, "100k-line diff (%s) %.3f s%n", label, elapsed / 1_000_000_000.0);
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

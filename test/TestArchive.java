import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

// Exercises archive restoration and the three example scripts through the command line.
public final class TestArchive {
    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("mvcs-archive-test-");
        try {
            Path archive = roundTrip(temp);
            damagedFiles(temp, archive);
            clashingWorkspace(temp, archive);
            scripts(temp);
            System.out.println("TestArchive passed");
        } finally {
            remove(temp.toFile());
        }
    }

    private static Path roundTrip(Path temp) throws IOException {
        Path source = Files.createDirectory(temp.resolve("source"));
        Path archive = temp.resolve("original archive.mvcs");
        Cli cli = new Cli(source);
        cli.ok("init");
        cli.ok("author", "Stored Writer");
        cli.ok("write", "alpha", "original\n");
        cli.ok("write", "gone", "delete me\n");
        cli.ok("write", "steady", "untouched\n");
        cli.ok("add", ".");
        cli.ok("commit", "-m", "A first commit");
        cli.ok("write", "alpha", "staged text\n");
        cli.ok("write", "z-dir/new file", "new text\n");
        Files.delete(source.resolve("gone"));
        cli.ok("add", ".");
        cli.ok("branch", "remembered");
        cli.ok("undo");
        cli.ok("write", "alpha", "unstaged edit\n");
        cli.ok("write", "ignored", "untracked text\n");
        cli.ok("write", "steady", "another unstaged edit\n");
        cli.ok("save", "../original archive.mvcs");
        check(Files.isRegularFile(archive), "archive path resolves from the caller");
        cli.error("existing repository", "load", archive.toString());

        Path target = Files.createDirectory(temp.resolve("target"));
        Files.createDirectory(target.resolve("z-dir"));
        Files.writeString(target.resolve("z-dir/unrelated"), "keep");
        Cli restored = new Cli(target);
        restored.ok("load", archive.toString());
        Path copy = temp.resolve("copy.mvcs");
        restored.ok("save", copy.toString());
        check(Files.mismatch(archive, copy) == -1L, "save, load, save byte equality");
        check(Files.readString(target.resolve("alpha")).equals("staged text\n"), "staged content restored");
        check(Files.readString(target.resolve("steady")).equals("untouched\n"), "HEAD content restored");
        check(Files.readString(target.resolve("z-dir/new file")).equals("new text\n"), "new staged file restored");
        check(Files.notExists(target.resolve("gone")), "staged deletion restored");
        check(Files.notExists(target.resolve("ignored")), "untracked file excluded");
        check(Files.readString(target.resolve("z-dir/unrelated")).equals("keep"), "unrelated file preserved");
        check(restored.ok("author").strip().equals("Stored Writer"), "author restored");
        check(restored.ok("status").contains("staged DELETED gone"), "deletion marking restored");
        restored.ok("verify");
        restored.ok("redo");
        check(restored.ok("branch").contains("remembered"), "redo history restored");
        restored.ok("undo", "2");
        check(!restored.ok("status").contains("staged "), "undo history restored");
        restored.ok("redo", "2");
        check(restored.ok("status").contains("staged NEW z-dir/new file"), "marking replays");
        return archive;
    }

    private static void damagedFiles(Path temp, Path archive) throws IOException {
        Path target = Files.createDirectory(temp.resolve("damaged"));
        Files.writeString(target.resolve("unrelated"), "keep");
        Cli cli = new Cli(target);
        Path bad = temp.resolve("damaged.mvcs");
        byte[] bytes = Files.readAllBytes(archive);
        byte[] changed = bytes.clone();
        int stateStart = afterLine(bytes, afterLine(bytes, 0));
        changed[stateStart] ^= 1;
        reject(cli, target, bad, changed, "checksum mismatch");

        byte[] cut = new byte[bytes.length - 1];
        System.arraycopy(bytes, 0, cut, 0, cut.length);
        reject(cli, target, bad, cut, "truncated");
        byte[] extra = new byte[bytes.length + 1];
        System.arraycopy(bytes, 0, extra, 0, bytes.length);
        reject(cli, target, bad, extra, "trailing data");

        Path sourceMeta = temp.resolve("source/.mvcs");
        int objectsHeader = stateStart + (int) Files.size(sourceMeta.resolve("state.txt"));
        byte[] objects = Files.readAllBytes(sourceMeta.resolve("objects.txt"));
        byte[] altered = objects.clone();
        altered[afterLine(altered, 0)] ^= 1;
        reject(cli, target, bad, replaceObjects(bytes, objectsHeader, altered), "altered");
        byte[] partial = new byte[objects.length - 1];
        System.arraycopy(objects, 0, partial, 0, partial.length);
        reject(cli, target, bad, replaceObjects(bytes, objectsHeader, partial), "incomplete object");
    }

    private static int afterLine(byte[] bytes, int start) {
        int end = start;
        while (bytes[end] != '\n') end++;
        return end + 1;
    }

    private static byte[] replaceObjects(byte[] archive, int start, byte[] objects) {
        String hash = Sha256.hex(new byte[0], objects, 0, objects.length);
        byte[] header = (objects.length + " " + hash + "\n").getBytes(StandardCharsets.US_ASCII);
        byte[] result = new byte[start + header.length + objects.length];
        System.arraycopy(archive, 0, result, 0, start);
        System.arraycopy(header, 0, result, start, header.length);
        System.arraycopy(objects, 0, result, start + header.length, objects.length);
        return result;
    }

    private static void reject(Cli cli, Path target, Path bad, byte[] bytes, String error) throws IOException {
        Files.write(bad, bytes);
        cli.error(error, "load", bad.toString());
        check(target.toFile().list().length == 1, "failed load left files behind");
        check(Files.readString(target.resolve("unrelated")).equals("keep"), "failed load modified unrelated file");
    }

    private static void clashingWorkspace(Path temp, Path archive) throws IOException {
        Path root = Files.createDirectory(temp.resolve("clash"));
        Path nested = Files.createDirectory(root.resolve("z-dir"));
        Path existing = Files.writeString(nested.resolve("new file"), "keep this");
        Cli cli = new Cli(root);
        cli.error("overwritten", "load", archive.toString());
        check(root.toFile().list().length == 1, "clash left workspace or metadata behind");
        check(nested.toFile().list().length == 1, "clash left files behind in existing directory");
        check(Files.readString(existing).equals("keep this"), "clashing file preserved");

        Files.delete(existing);
        Files.delete(nested);
        Path parentFile = Files.writeString(root.resolve("z-dir"), "parent is a file");
        cli.error("overwritten", "load", archive.toString());
        check(root.toFile().list().length == 1, "parent clash left files behind");
        check(Files.readString(parentFile).equals("parent is a file"), "clashing parent preserved");
    }

    private static void scripts(Path temp) throws IOException {
        Path scripts = Path.of("testdata").toAbsolutePath();
        Path demo = Files.createDirectory(temp.resolve("demo"));
        String shown = new Cli(demo).ok("run", scripts.resolve("demo.txt").toString());
        check(shown.contains("Merged side.") && shown.contains("Fast-forward."), "demo merges");
        check(shown.contains("undo merge side") && shown.contains("redo merge side"), "demo replays merge");
        check(shown.contains("(Side Author 3) side ending") && shown.contains("Author: Side Author"), "demo blame and filter");
        Path fromDemo = Files.createDirectory(temp.resolve("from-demo"));
        Cli restored = new Cli(fromDemo);
        restored.ok("load", demo.resolve("demo archive.mvcs").toString());
        check(Files.readString(fromDemo.resolve("docs/guides/quick start.txt"))
                .equals("main opening\nshared line\nside ending\n"), "demo archive restores merged file");

        Path conflict = Files.createDirectory(temp.resolve("conflict"));
        shown = new Cli(conflict).ok("run", scripts.resolve("conflict.txt").toString());
        check(shown.contains("Conflict in story.txt") && shown.contains("Merged side."), "conflict script resolves merge");
        check(Files.readString(conflict.resolve("story.txt"))
                .equals("main opening\nside opening\nshared line\ncombined ending\n"), "conflict answers applied");

        Path invalid = Files.createDirectory(temp.resolve("invalid"));
        Cli cli = new Cli(invalid);
        cli.error("unknown command", "run", scripts.resolve("invalid.txt").toString());
        String messages = cli.err.toString(StandardCharsets.UTF_8);
        int errors = 0;
        for (int start = 0; start < messages.length(); start = messages.indexOf('\n', start) + 1) {
            if (messages.startsWith("error: ", start)) errors++;
        }
        check(errors == 25, "invalid script produced an error for each malformed command: " + errors);
        check(cli.out.toString(StandardCharsets.UTF_8).contains("Usage: mvcs save FILE"), "run continued after errors");
        check(invalid.toFile().list().length == 0, "invalid script left files behind");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void remove(File file) throws IOException {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) remove(child);
        }
        Files.delete(file.toPath());
    }

    private static final class Cli {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final ByteArrayOutputStream err = new ByteArrayOutputStream();
        final CommandLine command;

        Cli(Path root) {
            command = new CommandLine(root, new PrintStream(out, false, StandardCharsets.UTF_8),
                    new PrintStream(err, false, StandardCharsets.UTF_8));
        }

        String ok(String... words) {
            check(execute(words) == 0 && err.size() == 0, err.toString(StandardCharsets.UTF_8));
            return out.toString(StandardCharsets.UTF_8);
        }

        void error(String expected, String... words) {
            int code = execute(words);
            String message = err.toString(StandardCharsets.UTF_8);
            check(code == 1 && message.startsWith("error: ") && message.contains(expected), message);
        }

        private int execute(String[] words) {
            out.reset();
            err.reset();
            return command.execute(words, new BufferedReader(new StringReader("")));
        }
    }
}

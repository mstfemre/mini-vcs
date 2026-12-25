import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;

// Exercises the command interface and verifies the resulting repositories in temporary directories.
public final class TestCli {
    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("mvcs-cli-").toRealPath();
        try {
            invalid(Files.createDirectory(temp.resolve("invalid")));
            subdirectory(Files.createDirectory(temp.resolve("paths")));
            scripts(Files.createDirectory(temp.resolve("scripts")));
            logDiffAndBlame(Files.createDirectory(temp.resolve("graph")));
            conflicts(Files.createDirectory(temp.resolve("conflict")));
            deleteConflicts(Files.createDirectory(temp.resolve("delete-conflict")));
            historyLimit(Files.createDirectory(temp.resolve("history")));
            System.out.println("TestCli passed");
        } finally {
            remove(temp);
        }
    }

    private static void invalid(Path root) throws Exception {
        ok(root, "init");
        String[][] cases = {
            {}, {"unknown"}, {"init", "extra"}, {"add"}, {"unstage", "--bogus"},
            {"commit", "-m"}, {"status", "extra"}, {"log", "--bogus"},
            {"checkout"}, {"branch", "-d"}, {"merge", "side", "--bogus"},
            {"diff", "a", "b", "c"}, {"undo", "0"}, {"redo", "x"}, {"blame"},
            {"ancestor", "HEAD"}, {"base", "HEAD", "main", "extra"}, {"history", "extra"},
            {"author", "one", "two"}, {"verify", "--bogus"}, {"shell", "extra"},
            {"run"}, {"help", "unknown"}, {"write", "file"}
        };
        for (String[] command : cases) {
            Result result = process(root, command);
            error(result, "Usage: mvcs");
        }
        error(command(root, "", "init"), "initialize");
        error(command(root, "", "run", "missing-script"), "missing-script");
        error(command(root, "", "log", "--since", "2025-02-29"), "invalid date");
        error(command(root, "", "log", "--author", "--oneline"), "missing value");
        error(command(root, "", "diff", "--"), "missing paths");
        error(command(root, "", "branch", "--bogus"), "unknown option");
        error(command(root, "", "checkout", "missing-ref"), "missing-ref");
        error(command(root, "", "undo"), "nothing to undo");
        error(command(root, "", "redo"), "nothing to redo");
    }

    private static void subdirectory(Path root) throws Exception {
        ok(root, "init");
        Path sub = Files.createDirectory(root.resolve("sub"));
        ok(sub, "write", "nested/txt space", "first\\nsecond");
        ok(sub, "write", "../top", "top\\n");
        Files.write(sub.resolve("nested/bad"), new byte[] {0});
        Files.write(sub.resolve("nested/utf8"), new byte[] {(byte) 0xff});
        Result bad = command(sub, "", "add", "nested/bad");
        error(bad, "not a text file");
        check(bad.err.contains("bad"), "direct add names binary path");
        Result added = command(sub, "", "add", "nested");
        check(added.code == 0, added.err);
        check(added.err.equals("warning: skipped sub/nested/bad (not a text file)" + System.lineSeparator()
                + "warning: skipped sub/nested/utf8 (not a text file)" + System.lineSeparator()),
                "directory reports both skipped paths: " + added.err);
        check(ok(sub, "status").contains("staged NEW sub/nested/txt space"), "status from a subdirectory");
        ok(sub, "unstage", "nested");
        check(!ok(root, "status").contains("staged NEW"), "unstage from a subdirectory");
        error(command(sub, "", "add", "../top", "nested/bad"), "not a text file");
        check(!ok(root, "status").contains("staged NEW"), "failed batch leaves the index intact");
        ok(sub, "add", "nested/txt space", "../top");
        ok(sub, "undo");
        check(!ok(root, "status").contains("staged NEW"), "one undo reverts all paths in an add");
        ok(sub, "redo");
        ok(sub, "author", "Stored Author");
        ok(sub, "commit", "--author", "Explicit Author", "-m", "subdirectory");
        check(ok(sub, "log", "--file", "nested/txt space").contains("Author: Explicit Author"), "subdirectory log filter");
        check(ok(sub, "author").strip().equals("Stored Author"), "stored author");
        check(ok(sub, "blame", "nested/txt space").contains("second"), "subdirectory blame");
        check(ok(sub, "blame", "../top").contains("top"), "parent path blame");
        Result external = process(sub, new String[] {"blame", "../top"});
        check(external.code == 0 && external.out.contains("(Explicit Author 1) top"), "real process in subdirectory");
        String diff = ok(sub, "diff", "--", "nested/txt space");
        check(diff.contains("No differences."), "subdirectory diff path");
        Files.write(root.resolve("untracked.bin"), new byte[] {0, 1, 2});
        ok(root, "diff");
        Files.delete(root.resolve("untracked.bin"));
        error(command(sub, "", "write", "../../escaped", "no"), "outside the repository");
        error(command(sub, "", "write", "../.mvcs/state.txt", "no"), "invalid workspace path");
        error(command(sub, "", "write", "new/.mvcs/../file", "no"), "invalid workspace path");
        error(command(sub, "", "write", "nested", "no"), "not a regular file");
        check(Files.readString(sub.resolve("nested/txt space")).equals("first\nsecond"), "write newline escape");
        symlinkWrites(root, sub);
        check(ok(root, "verify").contains("objects"), "verify objects");
    }

    private static void symlinkWrites(Path root, Path sub) throws IOException {
        Path link = sub.resolve("alias");
        try {
            Files.createSymbolicLink(link, root.resolve(".mvcs"));
        } catch (UnsupportedOperationException | IOException e) {
            return;
        }
        error(command(sub, "", "write", "alias/state.txt", "no"), "symbolic link");
        error(command(sub, "", "write", "alias/../top", "no"), "symbolic link");
        check(Files.readString(root.resolve("top")).equals("top\n"), "symlink paths leave files intact");
    }

    private static void scripts(Path root) throws IOException {
        Files.writeString(root.resolve("script"), "# comment\ninit\nwrite \"new folder/f\" \"line 1\\nline 2\"\n"
                + "add \"new folder\" # inline comment\ncommit -m \"quoted message\"\n"
                + "write \"unclosed\nstatus\nunknown\nlog --oneline\n");
        Result script = command(root, "", "run", "script");
        error(script, "unclosed quote");
        check(script.err.contains("unknown command"), "script continued after malformed input");
        check(script.out.contains("> log --oneline") && script.out.contains(" quoted message"), "script echo and log");
        check(Files.readString(root.resolve("new folder/f")).equals("line 1\nline 2"), "quoted script write");
        Result shell = command(root, "write empty \"\"\nwrite quote \"say \\\"hi\\\"\"\nauthor \"Shell User\"\nauthor\nexit\nunknown\n",
                "shell");
        check(shell.code == 0 && shell.out.contains("mvcs> ") && shell.out.contains("Shell User"), "interactive shell");
        check(Files.size(root.resolve("empty")) == 0, "quoted empty argument");
        check(Files.readString(root.resolve("quote")).equals("say \"hi\""), "escaped quote");
        check(ok(root, "help", "write").contains("\\n"), "write help documents escapes");
        check(command(root, "", "shell").code == 0, "shell exits at EOF");
    }

    private static void logDiffAndBlame(Path root) {
        ok(root, "init");
        commit(root, "common\\nbase left\\nmiddle\\nbase right\\n", "root", "Root");
        Commit original = Repository.open(root).headCommit();
        ok(root, "branch", "side");
        ok(root, "write", "main-only", "main");
        ok(root, "add", "main-only");
        commit(root, "common\\nour left\\nmiddle\\nbase right\\n", "left", "Left");
        Commit left = Repository.open(root).headCommit();
        ok(root, "checkout", "side");
        commit(root, "common\\nbase left\\nmiddle\\ntheir right\\n", "right", "Right");
        Commit right = Repository.open(root).headCommit();
        String first = new CommitOrder().before(left, right) ? "right" : "left";
        String second = first.equals("left") ? "right" : "left";
        ordered(ok(root, "log", "--oneline", "--all"), first, second, "root");
        String separate = ok(root, "log", "--oneline", "--graph", "--all");
        check(separate.contains("(main)") && separate.contains("(side)") && separate.contains("|"), "diverged graph lanes");
        ok(root, "checkout", "main");
        ok(root, "merge", "side");
        ordered(ok(root, "log", "--oneline"), "Merge side", first, second, "root");
        String graph = ok(root, "log", "--oneline", "--graph", "--all");
        ordered(graph, "Merge side", first, second, "root");
        check(graph.contains("* ") && graph.contains("\\") && graph.contains("/") && graph.contains("|")
                && graph.contains("(main)") && graph.contains("(side)"), "graph split and reunion: " + graph);
        String mainOnly = ok(root, "log", "--oneline", "--file", "main-only");
        check(mainOnly.endsWith(" left" + System.lineSeparator()) && !mainOnly.contains("Merge side"), "merge file filter");
        String fileLog = ok(root, "log", "--oneline", "--file", "f");
        check(fileLog.contains("Merge side"), "merge changed f relative to both parents");
        check(ok(root, "log", "--oneline", "--author", "Right", "-n", "1").strip().endsWith(" right"), "author and count");
        check(ok(root, "log", "--oneline", "-n", "0").contains("No versions to show."), "zero log limit");
        LocalDate day = Instant.ofEpochSecond(right.time).atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        check(ok(root, "log", "side", "--oneline", "--since", day.toString(), "--until", day.toString())
                .contains(" right"), "date boundaries include the whole local day");
        check(!ok(root, "log", "side", "--oneline", "--until", day.minusDays(1).toString()).contains(" right"),
                "until excludes a newer commit");
        check(ok(root, "ancestor", "side", "HEAD").strip().equals("true"), "ancestor with second parent");
        check(ok(root, "base", left.id, right.id).strip().equals(original.id), "common ancestor");

        ok(root, "write", "unchanged-f", "separate\\n");
        ok(root, "add", "unchanged-f");
        ok(root, "commit", "-m", "no change to f");
        String[] blame = ok(root, "blame", "f").strip().split("\\R");
        check(blame.length == 4, "blame line count");
        check(blame[0].equals(FileVersions.shortId(original) + " (Root 1) common"), "root provenance");
        check(blame[1].equals(FileVersions.shortId(left) + " (Left 2) our left"), "first parent provenance");
        check(blame[2].equals(FileVersions.shortId(original) + " (Root 3) middle"), "reunited root provenance");
        check(blame[3].equals(FileVersions.shortId(right) + " (Right 4) their right"), "second parent provenance");

        String committed = ok(root, "diff", original.id, left.id, "--", "f");
        check(committed.contains("1 1   common") && committed.contains("2 - - base left")
                && committed.contains("- 2 + our left") && committed.contains("1 added, 1 removed, 3 unchanged")
                && !committed.contains("main-only"), "committed diff lines and path filter");
        ok(root, "write", "f", "common\\nour left\\nmiddle\\nno final newline");
        String working = ok(root, "diff");
        check(working.contains("4 - - their right") && working.contains("- 4 + no final newline")
                && working.contains("\\ No newline at end of file"), "working diff and missing newline");
        check(ok(root, "diff", original.id, "--", "f").contains("2 added, 2 removed, 2 unchanged"),
                "working diff against an explicit commit");
    }

    private static void conflicts(Path root) throws IOException {
        fixture(root, false);
        resolved(root, "1\n", "ours\n");
        resolved(root, "wrong\n2\n", "theirs\n");
        resolved(root, "3\n", "ours\ntheirs\n");
        resolved(root, "4\ncustom\n.\n", "custom\n");
        aborted(root, "a\n");
        aborted(root, "");
        aborted(root, "4\nunfinished\n");
        check(!ok(root, "merge", "side", "--ours").contains("Conflict"), "automatic ours has no prompt");
        check(Files.readString(root.resolve("f")).equals("ours\n"), "automatic ours content");
        ok(root, "undo");
        ok(root, "merge", "side", "--theirs");
        check(Files.readString(root.resolve("f")).equals("theirs\n"), "automatic theirs content");
        ok(root, "undo");

        Path script = root.resolve("answers");
        Files.writeString(script, "merge side\n4\n# literal answer\ncustom\n.\nstatus\n");
        String run = ok(root, "run", "answers");
        check(run.contains("> status") && !run.contains("> 4"), "script consumes merge answers and resumes");
        check(Files.readString(root.resolve("f")).equals("# literal answer\ncustom\n"), "script custom conflict resolution");
        String blame = ok(root, "blame", "f");
        check(blame.contains("(Owner 1) # literal answer") && blame.contains("(Owner 2) custom"), "merge owns custom lines");
        ok(root, "undo");
        Files.writeString(script, "merge side\na\nstatus\n");
        Result abort = command(root, "", "run", "answers");
        error(abort, "merge aborted");
        check(abort.out.contains("> status"), "run continues after an aborted merge");
        Result shell = command(root, "merge side\n2\nstatus\nexit\n", "shell");
        check(shell.code == 0 && shell.out.contains("Conflict in f") && shell.out.contains("On branch main"),
                "shell consumes merge choices");
    }

    private static void deleteConflicts(Path root) throws IOException {
        fixture(root, true);
        Result ours = command(root, "1\n", "merge", "side");
        check(ours.code == 0 && ours.out.contains("(deleted)") && ours.out.contains("theirs"), "delete prompt contents");
        check(!Files.exists(root.resolve("f")), "delete choice keeps ours");
        ok(root, "undo");
        Result theirs = command(root, "2\n", "merge", "side");
        check(theirs.code == 0 && Files.readString(root.resolve("f")).equals("theirs\n"), "delete choice keeps theirs");
        ok(root, "undo");
        aborted(root, "a\n");
        aborted(root, "");
    }

    private static void fixture(Path root, boolean deleted) throws IOException {
        ok(root, "init");
        ok(root, "author", "Owner");
        commit(root, "base\\n", "base", "Root");
        ok(root, "branch", "side");
        if (deleted) {
            Files.delete(root.resolve("f"));
            ok(root, "add", "f");
            ok(root, "commit", "-m", "delete");
        } else commit(root, "ours\\n", "ours", "Main");
        ok(root, "checkout", "side");
        commit(root, "theirs\\n", "theirs", "Side");
        ok(root, "checkout", "main");
    }

    private static void resolved(Path root, String input, String expected) throws IOException {
        Result result = command(root, input, "merge", "side");
        check(result.code == 0 && result.out.contains("Ours:") && result.out.contains("Theirs:")
                && result.out.contains("ours") && result.out.contains("theirs"), "resolve line conflict: " + result.err);
        check(Files.readString(root.resolve("f")).equals(expected), "resolved content for " + input);
        ok(root, "undo");
    }

    private static void aborted(Path root, String input) throws IOException {
        Path state = root.resolve(".mvcs/state.txt");
        Path objects = root.resolve(".mvcs/objects.txt");
        Path file = root.resolve("f");
        byte[] beforeState = Files.readAllBytes(state);
        byte[] beforeObjects = Files.readAllBytes(objects);
        byte[] beforeFile = Files.exists(file) ? Files.readAllBytes(file) : null;
        error(command(root, input, "merge", "side"), "merge aborted at f");
        check(Arrays.equals(beforeState, Files.readAllBytes(state)), "abort preserves state");
        check(Arrays.equals(beforeObjects, Files.readAllBytes(objects)), "abort preserves objects");
        check(Arrays.equals(beforeFile, Files.exists(file) ? Files.readAllBytes(file) : null), "abort preserves workspace");
    }

    private static void historyLimit(Path root) throws IOException {
        ok(root, "init");
        ok(root, "branch", "oldest");
        ok(root, "branch", "older");
        for (int i = 0; i < 50; i++) {
            ok(root, "branch", "temporary");
            ok(root, "branch", "-d", "temporary");
        }
        History history = Repository.open(root).history();
        check(History.MAX_UNDO == 100 && history.undoCount() == 100, "persisted history cap");
        check(history.undoAt(99).description.equals("branch temporary"), "retains the newest entries");
        int blocks = 0;
        for (String line : Files.readAllLines(root.resolve(".mvcs/state.txt"))) if (line.startsWith("undo ")) blocks++;
        check(blocks == 100, "state file contains exactly 100 undo blocks");
        error(command(root, "", "undo", "101"), "only 100");
        ok(root, "undo", "100");
        check(ok(root, "history").contains("Undo (0)") && ok(root, "history").contains("Redo (100)"), "undo all retained");
        check(ok(root, "branch").contains(" oldest") && ok(root, "branch").contains(" older"), "dropped entries stay applied");
        ok(root, "redo", "100");
        check(Repository.open(root).history().undoCount() == 100, "cap after redo");
        ok(root, "undo");
        ok(root, "branch", "new-branch");
        check(ok(root, "history").contains("Redo (0)"), "new commands clear redo");
    }

    private static void commit(Path root, String text, String message, String author) {
        ok(root, "write", "f", text);
        ok(root, "add", "f");
        ok(root, "commit", "-m", message, "--author", author);
    }

    private static void ordered(String output, String... messages) {
        int previous = -1;
        for (String message : messages) {
            int found = output.indexOf(" " + message + System.lineSeparator(), previous + 1);
            check(found > previous, "expected log order at " + message + ": " + output);
            previous = found;
        }
    }

    private static Result process(Path dir, String[] arguments) throws Exception {
        Path classes = Path.of(TestCli.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String[] command = new String[arguments.length + 4];
        command[0] = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        command[1] = "-cp";
        command[2] = classes.toString();
        command[3] = "Main";
        System.arraycopy(arguments, 0, command, 4, arguments.length);
        Process process = new ProcessBuilder(command).directory(dir.toFile()).start();
        process.getOutputStream().close();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String err = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Result(process.waitFor(), out, err);
    }

    private static String ok(Path cwd, String... arguments) {
        Result result = command(cwd, "", arguments);
        check(result.code == 0 && result.err.isEmpty(), Arrays.toString(arguments) + ": " + result.err);
        return result.out;
    }

    private static Result command(Path cwd, String input, String... arguments) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        CommandLine cli = new CommandLine(cwd, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        int status = cli.execute(arguments, new BufferedReader(new StringReader(input)));
        return new Result(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static void error(Result result, String message) {
        check(result.code == 1 && result.err.startsWith("error: ") && result.err.contains(message),
                "expected error containing " + message + ", got " + result.code + ": " + result.err);
        check(!result.err.contains("Exception") && !result.err.contains("\tat "), "no stack trace: " + result.err);
    }

    private static void remove(Path path) throws IOException {
        if (!Files.isSymbolicLink(path) && Files.isDirectory(path)) {
            File[] children = path.toFile().listFiles();
            if (children == null) throw new IOException("cannot list " + path);
            for (File child : children) remove(child.toPath());
        }
        Files.delete(path);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class Result {
        final int code;
        final String out;
        final String err;

        Result(int code, String out, String err) {
            this.code = code;
            this.out = out;
            this.err = err;
        }
    }
}

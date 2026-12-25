import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;

// Resolves merge conflicts using a shared command input or a preselected side.
final class ConsoleResolver implements ConflictResolver {
    private final Repository repo;
    private final String branch;
    private final BufferedReader input;
    private final PrintStream out;
    private final int side;

    ConsoleResolver(Repository repo, String branch, BufferedReader input, PrintStream out, int side) {
        this.repo = repo;
        this.branch = branch;
        this.input = input;
        this.out = out;
        this.side = side;
    }

    public String[] resolveLines(String path, MergeChunk chunk) {
        if (side == 1) return chunk.ours;
        if (side == 2) return chunk.theirs;
        show(path, chunk.ours, chunk.theirs);
        switch (choice(path, true)) {
            case 1: return chunk.ours;
            case 2: return chunk.theirs;
            case 3: return both(chunk.ours, chunk.theirs);
            default: return custom(path);
        }
    }

    public int resolveDelete(String path, boolean oursDeleted) {
        if (side != 0) return side;
        ObjectStore store = repo.objects();
        Commit kept = oursDeleted ? repo.resolve(branch) : repo.headCommit();
        String[] content = FileVersions.lines(store, FileVersions.blob(store, kept, path));
        show(path, oursDeleted ? null : content, oursDeleted ? content : null);
        return choice(path, false);
    }

    private void show(String path, String[] ours, String[] theirs) {
        out.println("Conflict in " + path);
        showSide("Ours", ours);
        showSide("Theirs", theirs);
    }

    private void showSide(String name, String[] lines) {
        out.println(name + ":");
        if (lines == null) out.println("(deleted)");
        else if (lines.length == 0) out.println("(empty)");
        else for (String line : lines) {
            out.print(line);
            if (!line.endsWith("\n")) out.println();
        }
    }

    private int choice(String path, boolean text) {
        while (true) {
            out.print(text ? "1 ours, 2 theirs, 3 both, 4 type own text, a abort > " : "1 ours, 2 theirs, a abort > ");
            out.flush();
            String answer = read(path).strip();
            if (answer.equalsIgnoreCase("a")) throw aborted(path);
            if (answer.equals("1") || answer.equals("2")) return answer.charAt(0) - '0';
            if (text && (answer.equals("3") || answer.equals("4"))) return answer.charAt(0) - '0';
            out.println("Invalid choice. Try again.");
        }
    }

    private String[] custom(String path) {
        out.println("Enter replacement text. End with a single dot.");
        out.flush();
        DynamicArray<String> lines = new DynamicArray<>();
        while (true) {
            String line = read(path);
            if (line.equals(".")) break;
            lines.add(line + "\n");
        }
        String[] result = new String[lines.size()];
        for (int i = 0; i < result.length; i++) result[i] = lines.get(i);
        return result;
    }

    private static String[] both(String[] ours, String[] theirs) {
        String[] result = new String[ours.length + theirs.length];
        System.arraycopy(ours, 0, result, 0, ours.length);
        System.arraycopy(theirs, 0, result, ours.length, theirs.length);
        if (ours.length > 0 && theirs.length > 0 && !result[ours.length - 1].endsWith("\n")) {
            result[ours.length - 1] += "\n";
        }
        return result;
    }

    private String read(String path) {
        try {
            String line = input.readLine();
            if (line == null) throw aborted(path);
            return line;
        } catch (IOException e) {
            throw new VcsException("cannot read conflict choice for " + path + ": " + e.getMessage());
        }
    }

    private VcsException aborted(String path) {
        return new VcsException("merge aborted at " + path);
    }
}

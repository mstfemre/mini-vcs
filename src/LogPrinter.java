import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

// Walks reachable commits in generation order and prints the selected entries.
final class LogPrinter {
    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private final Repository repo;
    private final Options options;
    private final String file;
    private final PrintStream out;
    private final HashMap<String> labels = new HashMap<>();
    private final HashMap<Boolean> seen = new HashMap<>();
    private final MaxHeap<Commit> pending = new MaxHeap<>(new CommitOrder());

    private LogPrinter(Repository repo, Options options, String file, PrintStream out) {
        this.repo = repo;
        this.options = options;
        this.file = file;
        this.out = out;
    }

    static void print(Repository repo, Path cwd, Options options, PrintStream out) {
        String file = options.file == null ? null : CliPaths.relative(repo, cwd, options.file);
        if (".".equals(file)) throw new VcsException("expected a file path: " + options.file);
        new LogPrinter(repo, options, file, out).walk();
    }

    private void walk() {
        tip(options.version == null ? repo.headCommit() : repo.resolve(options.version));
        for (String name : repo.branches()) {
            String id = repo.branchId(name);
            if (id.isEmpty()) continue;
            String previous = labels.get(id);
            labels.put(id, previous == null ? name : previous + ", " + name);
            if (options.all) tip(repo.resolve(id));
        }
        GraphPrinter graph = options.graph ? new GraphPrinter(out) : null;
        int printed = 0;
        while (!pending.isEmpty() && printed < options.limit) {
            Commit commit = pending.poll();  // children come before parents
            for (Commit parent : commit.parents) enqueue(parent);  // parents wait in the heap
            boolean show = matches(commit);  // author, date and file filters
            if (graph != null) graph.print(commit, show ? display(commit) : null);
            else if (show) for (String line : display(commit)) out.println(line);
            if (show) printed++;
        }
        if (printed == 0) out.println("No versions to show.");
    }

    private void tip(Commit commit) {
        if (commit != null) enqueue(commit);
    }

    private void enqueue(Commit commit) {
        if (seen.containsKey(commit.id)) return;  // do not visit a commit twice
        seen.put(commit.id, true);
        pending.add(commit);
    }

    private boolean matches(Commit commit) {
        if (options.author != null && !options.author.equals(commit.author)) return false;
        if (commit.time < options.since || commit.time > options.until) return false;
        if (file == null) return true;
        ObjectStore store = repo.objects();
        String blob = FileVersions.blob(store, commit, file);
        if (commit.parents.length == 0) return blob != null;
        for (Commit parent : commit.parents) {
            if (Operation.same(blob, FileVersions.blob(store, parent, file))) return false;
        }
        return true;
    }

    private String[] display(Commit commit) {
        String label = labels.get(commit.id);
        String refs = label == null ? "" : " (" + label + ")";
        if (options.oneline) return new String[] {FileVersions.shortId(commit) + refs + " " + FileVersions.subject(commit)};
        DynamicArray<String> lines = new DynamicArray<>();
        lines.add("commit " + commit.id + refs);
        lines.add("Author: " + commit.author);
        lines.add("Date:   " + DATE.format(Instant.ofEpochSecond(commit.time)));
        lines.add("");
        int start = 0;
        for (int i = 0; i <= commit.message.length(); i++) {
            if (i == commit.message.length() || commit.message.charAt(i) == '\n') {
                lines.add("    " + commit.message.substring(start, i));
                start = i + 1;
            }
        }
        String[] result = new String[lines.size()];
        for (int i = 0; i < result.length; i++) result[i] = lines.get(i);
        return result;
    }

    static final class Options {
        String version;
        String author;
        String file;
        int limit = Integer.MAX_VALUE;
        long since = Long.MIN_VALUE;
        long until = Long.MAX_VALUE;
        boolean graph;
        boolean all;
        boolean oneline;

        Options(Arguments args) {
            HashMap<Boolean> used = new HashMap<>();
            for (int i = 0; i < args.size(); i++) {
                String option = args.get(i);
                if (option.startsWith("-")) {
                    if (used.containsKey(option)) throw args.error("repeated option: " + option);
                    used.put(option, true);
                }
                switch (option) {
                    case "--graph": graph = true; break;
                    case "--all": all = true; break;
                    case "--oneline": oneline = true; break;
                    case "-n": limit = args.number(args.value(i++), 0); break;
                    case "--author": author = args.value(i++); break;
                    case "--since": since = date(args, args.value(i++)); break;
                    case "--until": until = date(args, args.value(i++)) + 86_399; break;
                    case "--file": file = args.value(i++); break;
                    default:
                        if (option.startsWith("-")) throw args.error("unknown option: " + option);
                        if (version != null) throw args.error("too many versions");
                        version = option;
                }
            }
            if (since > until) throw args.error("--since must be on or before --until");
        }

        private static long date(Arguments args, String value) {
            if (value.length() == 10 && value.charAt(4) == '-' && value.charAt(7) == '-') {
                try {
                    return LocalDate.parse(value).atStartOfDay(ZoneId.systemDefault()).toEpochSecond();
                } catch (DateTimeParseException e) {
                    throw args.error("invalid date: " + value);
                }
            }
            throw args.error("invalid date: " + value);
        }
    }
}

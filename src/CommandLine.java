import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

// Dispatches commands and shares the open repository across a shell or script.
final class CommandLine {
    private final Path directory;
    private final PrintStream out;
    private final PrintStream err;
    private final HashMap<Boolean> scripts = new HashMap<>();
    private Repository repository;

    CommandLine(Path directory, PrintStream out, PrintStream err) {
        this.directory = directory;
        this.out = out;
        this.err = err;
    }

    int execute(String[] words, BufferedReader input) {
        try {
            return dispatch(new Arguments(words), input);
        } catch (IOException | RuntimeException e) {
            return error(e);
        }
    }

    private int dispatch(Arguments args, BufferedReader input) throws IOException {
        switch (args.command) {
            case "init":
                args.count(0, 0);
                repository = Repository.init(directory);
                out.println("Initialized repository in " + repository.root());
                break;
            case "add", "unstage": mark(args); break;
            case "commit": commit(args); break;
            case "status": status(args); break;
            case "log":
                LogPrinter.Options options = new LogPrinter.Options(args);
                LogPrinter.print(repo(), cwd(), options, out);
                break;
            case "checkout":
                args.count(1, 1);
                String version = args.positional(0);
                repo().checkout(version);
                out.println("Checked out " + version + ".");
                break;
            case "branch": branch(args); break;
            case "merge": merge(args, input); break;
            case "diff": diff(args); break;
            case "undo", "redo": replay(args); break;
            case "blame":
                args.count(1, 2);
                String file = args.positional(0);
                String ref = args.size() == 2 ? args.positional(1) : null;
                Blame.print(repo(), path(file), ref, out);
                break;
            case "ancestor", "base": ancestry(args); break;
            case "history": history(args); break;
            case "author": author(args); break;
            case "verify":
                args.count(0, 0);
                out.println("Verified " + repo().objects().verifyAll() + " objects.");
                break;
            case "save", "load": archive(args); break;
            case "help": help(args); break;
            case "write":
                args.count(2, 2);
                String target = args.positional(0);
                CliPaths.write(repo(), cwd(), target, args.get(1));
                break;
            case "shell":
                args.count(0, 0);
                return loop(input, true);
            case "run":
                args.count(1, 1);
                return run(args.positional(0));
            default: throw args.error("unknown command");
        }
        return 0;
    }

    private Repository repo() {
        if (repository == null) repository = Repository.open(directory);
        return repository;
    }

    private Path cwd() throws IOException {
        return directory.toRealPath();
    }

    private String path(String input) throws IOException {
        return CliPaths.relative(repo(), cwd(), input);
    }

    private void mark(Arguments args) throws IOException {
        args.count(1, Integer.MAX_VALUE);
        int start = args.get(0).equals("--") ? 1 : 0;
        if (start == args.size()) throw args.error("missing paths");
        String[] paths = new String[args.size() - start];
        for (int i = start; i < args.size(); i++) {
            paths[i - start] = start == 0 ? args.positional(i) : args.get(i);
        }
        for (int i = 0; i < paths.length; i++) paths[i] = path(paths[i]);
        if (args.command.equals("unstage")) repo().unstageAll(paths);
        else {
            DynamicArray<String> skipped = repo().addAll(paths);
            for (int i = 0; i < skipped.size(); i++) {
                err.println("warning: skipped " + skipped.get(i) + " (not a text file)");
            }
        }
        int marked = repo().stagedCount();
        out.println("Files marked for recording: " + marked + ".");
    }

    private void commit(Arguments args) {
        String message = null;
        String author = null;
        for (int i = 0; i < args.size(); i++) {
            String flag = args.get(i);
            if (flag.equals("-m") && message == null) message = args.value(i++);
            else if (flag.equals("--author") && author == null) author = args.value(i++);
            else throw args.error("unexpected argument: " + flag);
        }
        if (message == null) throw args.error("missing -m MSG");
        Commit commit = repo().commit(message, author);
        out.println(FileVersions.shortId(commit) + " " + FileVersions.subject(commit));
    }

    private void status(Arguments args) {
        args.count(0, 0);
        Repository repo = repo();
        Status status = repo.status();
        out.println(repo.branchId(repo.head()) == null ? "Detached HEAD at " + repo.head() : "On branch " + repo.head());
        for (Status.Staged entry : status.staged) out.println("staged " + entry.kind + " " + entry.path);
        for (String path : status.modified) out.println("modified " + path);
        for (String path : status.deleted) out.println("deleted " + path);
        for (String path : status.untracked) out.println("untracked " + path);
        if (status.staged.length + status.modified.length + status.deleted.length + status.untracked.length == 0) {
            out.println("Workspace clean.");
        }
    }

    private void branch(Arguments args) {
        args.count(0, 2);
        if (args.size() == 0) {
            Repository repo = repo();
            for (String name : repo.branches()) {
                String id = repo.branchId(name);
                out.println((name.equals(repo.head()) ? "* " : "  ") + name
                        + (id.isEmpty() ? " (unborn)" : " " + id.substring(0, 8)));
            }
        } else {
            String first = args.get(0);
            if (first.equals("-d") || first.equals("-D")) {
                args.count(2, 2);
                String name = args.positional(1);
                repo().deleteBranch(name, first.equals("-D"));
                out.println("Deleted branch " + name + ".");
            } else {
                String name = args.positional(0);
                String version = args.size() == 1 ? "HEAD" : args.positional(1);
                repo().createBranch(name, version);
                out.println("Created branch " + name + ".");
            }
        }
    }

    private void merge(Arguments args, BufferedReader input) {
        args.count(1, 2);
        String branch = args.positional(0);
        int side = 0;
        if (args.size() == 2) {
            switch (args.get(1)) {
                case "--ours": side = 1; break;
                case "--theirs": side = 2; break;
                default: throw args.error("unknown option: " + args.get(1));
            }
        }
        Repository repo = repo();
        out.println(repo.merge(branch, new ConsoleResolver(repo, branch, input, out, side), null));
    }

    private void diff(Arguments args) throws IOException {
        int versions = 0;
        while (versions < args.size() && !args.get(versions).equals("--")) {
            args.positional(versions);
            if (++versions > 2) throw args.error("too many versions");
        }
        if (versions == args.size() - 1) throw args.error("missing paths after --");
        String[] filters = new String[Math.max(0, args.size() - versions - 1)];
        for (int i = 0; i < filters.length; i++) filters[i] = path(args.get(versions + 1 + i));
        Repository repo = repo();
        Commit before = versions == 0 ? repo.headCommit() : repo.resolve(args.get(0));
        Commit after = versions == 2 ? repo.resolve(args.get(1)) : null;
        DiffPrinter.print(repo, before, after, versions < 2, filters, out);
    }

    private void replay(Arguments args) {
        args.count(0, 1);
        int count = args.size() == 0 ? 1 : args.number(args.get(0), 1);
        boolean undo = args.command.equals("undo");
        Repository repo = repo();
        int available = undo ? repo.history().undoCount() : repo.history().redoCount();
        if (count > available) {
            throw new VcsException(available == 0 ? "nothing to " + args.command
                    : "only " + available + " steps to " + args.command);
        }
        for (int i = 0; i < count; i++) {
            Operation op = undo ? repo.undo() : repo.redo();
            out.println(args.command + " " + op.description);
        }
    }

    private void ancestry(Arguments args) {
        args.count(2, 2);
        String a = args.positional(0);
        String b = args.positional(1);
        Commit first = repo().resolve(a);
        Commit second = repo().resolve(b);
        if (args.command.equals("ancestor")) out.println(CommitGraph.isAncestor(first, second));
        else {
            Commit base = CommitGraph.commonAncestor(first, second);
            out.println(base == null ? "No common ancestor." : base.id);
        }
    }

    private void history(Arguments args) {
        args.count(0, 0);
        History history = repo().history();
        out.println("Undo (" + history.undoCount() + ")");
        for (int i = 0; i < history.undoCount(); i++) out.println("  " + history.undoAt(i).description);
        out.println("Redo (" + history.redoCount() + ")");
        for (int i = 0; i < history.redoCount(); i++) out.println("  " + history.redoAt(i).description);
    }

    private void author(Arguments args) {
        args.count(0, 1);
        if (args.size() == 0) out.println(repo().authorFor(null));
        else {
            String name = args.positional(0);
            repo().setAuthor(name);
            out.println("Author set to " + name + ".");
        }
    }

    private void archive(Arguments args) throws IOException {
        args.count(1, 1);
        String name = args.positional(0);
        Path root = cwd();
        Path file = CliPaths.from(root, name);
        if (args.command.equals("save")) {
            Archive.save(repo(), file);
            out.println("Saved " + name + ".");
        } else {
            Archive.load(root, file);
            repository = null;
            out.println("Loaded " + name + ".");
        }
    }

    private void help(Arguments args) {
        args.count(0, 1);
        if (args.size() == 1) {
            String name = args.positional(0);
            String usage = Arguments.usage(name);
            if (usage == null) throw args.error("unknown command: " + name);
            out.println("Usage: mvcs " + usage);
            if (name.equals("write")) out.println("Script helper. Use \\n for a newline in TEXT.");
            if (name.equals("shell")) out.println("Type exit or send EOF to leave the shell.");
        } else {
            out.println("Usage: mvcs COMMAND [ARGS]");
            for (String usage : Arguments.usages()) out.println("  " + usage);
        }
    }

    private int run(String file) throws IOException {
        Path path;
        try {
            path = CliPaths.from(directory, file).toRealPath();
        } catch (IOException e) {
            throw new VcsException("cannot open script " + file + ": " + e.getMessage());
        }
        if (!Files.isRegularFile(path)) throw new VcsException("not a script file: " + file);
        String key = path.toString();
        if (scripts.containsKey(key)) throw new VcsException("script is already running: " + file);
        scripts.put(key, true);
        try (BufferedReader script = Files.newBufferedReader(path)) {
            return loop(script, false);
        } finally {
            scripts.remove(key);
        }
    }

    private int loop(BufferedReader input, boolean interactive) throws IOException {
        int result = 0;
        while (true) {
            if (interactive) {
                out.print("mvcs> ");
                out.flush();
            }
            String line = input.readLine();
            if (line == null) return result;
            String start = line.stripLeading();
            if (start.isEmpty() || start.startsWith("#")) continue;
            if (!interactive) out.println("> " + line);
            try {
                String[] words = Tokenizer.split(line);
                if (interactive && words.length == 1 && words[0].equals("exit")) return result;
                if (words.length > 0 && execute(words, input) != 0) result = 1;
            } catch (VcsException e) {
                result = error(e);
            }
        }
    }

    private int error(Exception error) {
        String message = error.getMessage();
        err.println("error: " + (message == null || message.isBlank() ? "command failed" : message));
        return 1;
    }
}

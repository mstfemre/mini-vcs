// Validates command syntax and supplies the usage text shared by help and errors.
final class Arguments {
    private static final String[] USAGES = {
        "init", "add PATH...", "unstage PATH...", "commit -m MSG [--author NAME]", "status",
        "log [VERSION] [--graph] [--all] [--oneline] [-n N] [--author NAME] "
                + "[--since YYYY-MM-DD] [--until YYYY-MM-DD] [--file PATH]",
        "checkout VERSION", "branch [NAME [VERSION]] | branch -d NAME | branch -D NAME",
        "merge BRANCH [--ours|--theirs]", "diff [V1 [V2]] [-- PATH...]",
        "undo [N]", "redo [N]", "blame PATH [VERSION]", "ancestor A B", "base A B",
        "history", "author [NAME]", "verify", "save FILE", "load FILE",
        "shell", "run FILE", "help [COMMAND]", "write FILE TEXT"
    };

    private final String[] words;
    final String command;

    Arguments(String[] words) {
        this.words = words;
        command = words.length == 0 ? "" : words[0];
        if (usage(command) == null) {
            String problem = command.isEmpty() ? "missing command" : "unknown command: " + command;
            throw new VcsException(problem + "\nUsage: mvcs COMMAND [ARGS] (see mvcs help)");
        }
    }

    int size() {
        return words.length - 1;
    }

    String get(int index) {
        return words[index + 1];
    }

    String positional(int index) {
        String value = get(index);
        if (value.startsWith("-")) throw error("unknown option: " + value);
        return value;
    }

    String value(int index) {
        if (index + 1 >= size() || get(index + 1).startsWith("--") || get(index + 1).equals("-m")) {
            throw error("missing value for " + get(index));
        }
        return get(index + 1);
    }

    void count(int min, int max) {
        if (size() < min) throw error("missing arguments");
        if (size() > max) throw error("too many arguments");
    }

    int number(String value, int minimum) {
        if (value.isEmpty()) throw error("invalid count: " + value);
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) < '0' || value.charAt(i) > '9') throw error("invalid count: " + value);
        }
        try {
            int number = Integer.parseInt(value);
            if (number >= minimum) return number;
        } catch (NumberFormatException e) {
            throw error("invalid count: " + value);
        }
        throw error("invalid count: " + value);
    }

    VcsException error(String message) {
        return new VcsException(message + "\nUsage: mvcs " + usage(command));
    }

    static String usage(String command) {
        for (String usage : USAGES) {
            if (usage.equals(command) || usage.startsWith(command + " ")) return usage;
        }
        return null;
    }

    static String[] usages() {
        return USAGES.clone();
    }
}

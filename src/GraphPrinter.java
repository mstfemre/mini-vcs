import java.io.PrintStream;

// Opens a lane when a tip is reached and connects lanes as parents replace children.
final class GraphPrinter {
    private DynamicArray<Commit> lanes = new DynamicArray<>();
    private final PrintStream out;
    private final StringBuilder hidden = new StringBuilder();

    GraphPrinter(PrintStream out) {
        this.out = out;
    }

    void print(Commit commit, String[] details) {
        if (position(lanes, commit) < 0) lanes.add(commit);  // a new lane for a new tip
        int at = position(lanes, commit);
        if (details != null) {
            out.print(hidden);
            hidden.setLength(0);
            out.println(rails(at) + " " + details[0]);  // * marks this commit
        }

        DynamicArray<Commit> next = new DynamicArray<>();
        for (int i = 0; i < lanes.size(); i++) {
            if (i != at) next.add(lanes.get(i));  // other lanes stay the same
            else for (Commit parent : commit.parents) {  // parents take this lane
                if (position(lanes, parent) < 0 && position(next, parent) < 0) next.add(parent);
            }
        }

        connect(commit, next, details != null);
        lanes = next;
        if (details != null) {
            String prefix = rails(-1);
            for (int i = 1; i < details.length; i++) {
                if (prefix.isEmpty()) out.println(details[i]);
                else out.println(prefix + " " + details[i]);
            }
        }
    }

    private String rails(int star) {
        StringBuilder row = new StringBuilder();
        for (int i = 0; i < lanes.size(); i++) {
            if (i > 0) row.append(' ');
            row.append(i == star ? '*' : '|');
        }
        return row.toString();
    }

    private static int position(DynamicArray<Commit> lanes, Commit commit) {
        for (int i = 0; i < lanes.size(); i++) if (lanes.get(i) == commit) return i;
        return -1;
    }

    // Connect parents and carry the other tips across the same row.
    private void connect(Commit commit, DynamicArray<Commit> next, boolean visible) {
        HashMap<Integer> columns = new HashMap<>();
        for (int i = 0; i < next.size(); i++) columns.put(next.get(i).id, 2 * i);
        char[] row = new char[2 * Math.max(lanes.size(), next.size())];
        for (int i = 0; i < row.length; i++) row[i] = ' ';
        boolean moved = false;
        for (int i = 0; i < lanes.size(); i++) {
            Commit lane = lanes.get(i);
            if (lane == commit) {
                for (Commit parent : commit.parents) moved |= edge(row, 2 * i, columns.get(parent.id));
            } else moved |= edge(row, 2 * i, columns.get(lane.id));
        }
        if (moved) {
            String connection = new String(row).stripTrailing();
            if (visible) out.println(connection);
            else hidden.append(connection).append(System.lineSeparator());
        }
    }

    private static boolean edge(char[] row, int from, int to) {
        if (from == to) {
            mark(row, from, '|');
            return false;
        }
        int step = from < to ? 1 : -1;
        for (int i = from + step; i != to; i += step) {
            mark(row, i, i + step == to ? (step > 0 ? '\\' : '/') : '-');
        }
        return true;
    }

    private static void mark(char[] row, int index, char symbol) {
        if (row[index] == ' ' || row[index] == symbol) row[index] = symbol;
        else row[index] = '+';
    }
}

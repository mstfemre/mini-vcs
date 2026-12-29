// Keeps two persistent stacks so a command can propose history before saving it.
public final class History {
    public static final int MAX_UNDO = 100;
    final Node undo;  // top of the undo stack
    final Node redo;  // top of the redo stack

    History(Node undo, Node redo) {
        this.undo = newest(undo, MAX_UNDO);
        this.redo = newest(redo, MAX_UNDO - undoCount());
    }

    public int undoCount() {
        return undo == null ? 0 : undo.size;
    }

    public int redoCount() {
        return redo == null ? 0 : redo.size;
    }

    public Operation undoAt(int fromTop) {
        return at(undo, fromTop);
    }

    public Operation redoAt(int fromTop) {
        return at(redo, fromTop);
    }

    History record(Operation operation) {
        return new History(new Node(operation, undo), null);  // push to undo, clear redo
    }

    History move(boolean forward) {  // take from one stack, push to the other
        if (forward) return new History(new Node(redo.operation, undo), redo.next);  // redo
        return new History(undo.next, new Node(undo.operation, redo));  // undo
    }

    private static Operation at(Node node, int fromTop) {
        if (node == null || fromTop < 0 || fromTop >= node.size) throw new VcsException("no such history entry");
        for (int i = 0; i < fromTop; i++) node = node.next;
        return node.operation;
    }

    // Copy the retained prefix so older nodes are no longer referenced.
    private static Node newest(Node stack, int limit) {
        if (stack == null || stack.size <= limit) return stack;  // under the limit
        Operation[] retained = new Operation[limit];
        for (int i = 0; i < limit; i++) {
            retained[i] = stack.operation;
            stack = stack.next;
        }
        Node result = null;
        for (int i = limit - 1; i >= 0; i--) result = new Node(retained[i], result);
        return result;
    }

    static Node reverse(Node stack) {
        Node result = null;
        for (Node node = stack; node != null; node = node.next) result = new Node(node.operation, result);
        return result;
    }

    static final class Node {
        final Operation operation;
        final Node next;
        final int size;

        Node(Operation operation, Node next) {
            this.operation = operation;
            this.next = next;
            size = next == null ? 1 : next.size + 1;
        }
    }
}

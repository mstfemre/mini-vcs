// A linked stack whose indexed access starts at the top.
public class Stack<T> {
    // A stack entry linked to the entry below it.
    private static class Node<T> {
        final T value;
        final Node<T> next;

        Node(T value, Node<T> next) {
            this.value = value;
            this.next = next;
        }
    }

    private Node<T> top;
    private int size;

    public void push(T value) {
        top = new Node<>(value, top);  // the new node points to the old top
        size++;
    }

    public T pop() {
        T value = peek();
        top = top.next;  // the node below becomes the top
        size--;
        return value;
    }

    public T peek() {
        if (top == null) {
            throw new VcsException("Stack is empty");
        }
        return top.value;
    }

    public boolean isEmpty() {
        return top == null;
    }

    public int size() {
        return size;
    }

    public void clear() {
        top = null;
        size = 0;
    }

    public T get(int fromTop) {
        if (fromTop < 0 || fromTop >= size) {
            throw new VcsException("Stack index out of bounds: " + fromTop);
        }
        Node<T> node = top;
        for (int index = 0; index < fromTop; index++) {
            node = node.next;
        }
        return node.value;
    }
}

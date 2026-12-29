// A binary heap that polls the greatest element in the supplied order.
public class MaxHeap<T> {
    private final Order<T> order;
    private final DynamicArray<T> elements = new DynamicArray<>();

    public MaxHeap(Order<T> order) {
        this.order = order;
    }

    public void add(T value) {
        int index = elements.size();
        elements.add(value);  // add at the end
        while (index > 0) {
            int parent = (index - 1) / 2;  // parent index in the array
            T parentValue = elements.get(parent);
            if (!order.before(parentValue, value)) {  // parent is large enough: stop
                break;
            }
            elements.set(index, parentValue);  // move the parent down
            index = parent;
        }
        elements.set(index, value);
    }

    public T poll() {
        if (isEmpty()) {
            return null;
        }
        T result = elements.get(0);  // the root is the largest
        T last = elements.removeLast();  // the last element fills the gap
        if (!isEmpty()) {
            siftDown(last);
        }
        return result;
    }

    public boolean isEmpty() {
        return elements.size() == 0;
    }

    public int size() {
        return elements.size();
    }

    private void siftDown(T value) {
        int index = 0;
        int size = elements.size();
        while (index < size / 2) {
            int child = index * 2 + 1;  // left child, right child is child + 1
            if (child + 1 < size && order.before(elements.get(child), elements.get(child + 1))) {
                child++;  // choose the larger child
            }
            T childValue = elements.get(child);
            if (!order.before(value, childValue)) {
                break;
            }
            elements.set(index, childValue);  // move the child up
            index = child;
        }
        elements.set(index, value);
    }
}

// Tests whether the first element precedes the second in ascending order.
interface Order<T> {
    boolean before(T a, T b);
}

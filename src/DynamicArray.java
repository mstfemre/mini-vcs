// An array that grows as elements are appended.
public class DynamicArray<T> {
    private Object[] elements = new Object[8];
    private int size;

    public void add(T value) {
        if (size == elements.length) {
            Object[] larger = new Object[elements.length * 2];
            System.arraycopy(elements, 0, larger, 0, size);
            elements = larger;
        }
        elements[size++] = value;
    }

    @SuppressWarnings("unchecked")
    public T get(int index) {
        checkIndex(index);
        return (T) elements[index];
    }

    public void set(int index, T value) {
        checkIndex(index);
        elements[index] = value;
    }

    public T removeLast() {
        T value = get(size - 1);
        elements[--size] = null;
        return value;
    }

    public int size() {
        return size;
    }

    public void clear() {
        while (size > 0) {
            elements[--size] = null;
        }
    }

    private void checkIndex(int index) {
        if (index < 0 || index >= size) {
            throw new VcsException("Array index out of bounds: " + index);
        }
    }
}

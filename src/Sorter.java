// A stable merge sort for strings in their natural order.
public class Sorter {
    public static void sort(String[] values) {
        sort(values, new String[values.length], 0, values.length);
    }

    private static void sort(String[] values, String[] scratch, int start, int end) {
        if (end - start < 2) {
            return;
        }
        int middle = start + (end - start) / 2;
        sort(values, scratch, start, middle);
        sort(values, scratch, middle, end);

        int left = start;
        int right = middle;
        for (int index = start; index < end; index++) {
            if (right == end || (left < middle && values[left].compareTo(values[right]) <= 0)) {
                scratch[index] = values[left++];
            } else {
                scratch[index] = values[right++];
            }
        }
        System.arraycopy(scratch, start, values, start, end - start);
    }
}

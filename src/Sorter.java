// A stable merge sort for strings in their natural order.
public class Sorter {
    public static void sort(String[] values) {
        sort(values, new String[values.length], 0, values.length);
    }

    private static void sort(String[] values, String[] scratch, int start, int end) {
        if (end - start < 2) {  // 0 or 1 element is already sorted
            return;
        }
        int middle = start + (end - start) / 2;
        sort(values, scratch, start, middle);  // sort the left half
        sort(values, scratch, middle, end);  // sort the right half

        int left = start;
        int right = middle;
        for (int index = start; index < end; index++) {  // merge; <= keeps equal items in order
            if (right == end || (left < middle && values[left].compareTo(values[right]) <= 0)) {
                scratch[index] = values[left++];  // take from the left half
            } else {
                scratch[index] = values[right++];  // take from the right half
            }
        }
        System.arraycopy(scratch, start, values, start, end - start);  // copy the merged part back
    }
}

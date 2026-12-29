// Finds an exact longest common subsequence and turns it into an edit script.
public class Diff {
    public static int[] match(String[] a, String[] b) {
        HashMap<Integer> ids = new HashMap<>();
        int[] aIds = intern(a, ids);  // each distinct line gets a number
        int[] bIds = intern(b, ids);
        int[] matches = new int[a.length];
        for (int index = 0; index < matches.length; index++) {
            matches[index] = -1;  // -1 means the line was deleted
        }

        int start = 0;
        int aEnd = a.length;
        int bEnd = b.length;
        while (start < aEnd && start < bEnd && aIds[start] == bIds[start]) {  // same start
            matches[start] = start;
            start++;
        }
        while (aEnd > start && bEnd > start && aIds[aEnd - 1] == bIds[bEnd - 1]) {  // same end
            matches[--aEnd] = --bEnd;
        }
        if (aEnd > start && bEnd > start) {
            matchRemaining(aIds, bIds, start, aEnd, bEnd, ids.size(), matches);  // Myers for rest
        }
        return matches;
    }

    public static DynamicArray<DiffLine> script(String[] a, String[] b) {
        int[] matches = match(a, b);
        DynamicArray<DiffLine> result = new DynamicArray<>();
        int oldIndex = 0;
        int newIndex = 0;
        for (int index = 0; index <= a.length; index++) {
            int nextNew = index == a.length ? b.length : matches[index];
            if (nextNew < 0) {
                continue;
            }
            while (oldIndex < index) {
                result.add(new DiffLine('-', oldIndex + 1, 0, a[oldIndex]));  // deleted line
                oldIndex++;
            }
            while (newIndex < nextNew) {
                result.add(new DiffLine('+', 0, newIndex + 1, b[newIndex]));  // inserted line
                newIndex++;
            }
            if (index < a.length) {
                result.add(new DiffLine(' ', index + 1, nextNew + 1, a[index]));  // unchanged line
                oldIndex++;
                newIndex++;
            }
        }
        return result;
    }

    private static int[] intern(String[] lines, HashMap<Integer> ids) {
        int[] result = new int[lines.length];
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index];
            Integer id = ids.get(line);
            if (id == null) {
                id = ids.size();
                ids.put(line, id);
            }
            result[index] = id;
        }
        return result;
    }

    // Discard IDs absent from either trimmed side while preserving original line numbers.
    private static void matchRemaining(int[] a, int[] b, int start, int aEnd, int bEnd,
                                       int count, int[] matches) {
        int[] sides = new int[count];
        for (int index = start; index < aEnd; index++) {
            sides[a[index]] |= 1;
        }
        for (int index = start; index < bEnd; index++) {
            sides[b[index]] |= 2;
        }
        Side left = new Side(a, start, aEnd, sides);
        Side right = new Side(b, start, bEnd, sides);
        if (left.size != 0 && right.size != 0) {
            new Myers(left, right, matches).match(0, left.size, 0, right.size);
        }
    }

    // A compacted sequence with the original position of every retained ID.
    private static class Side {
        final int[] ids;
        final int[] positions;
        int size;

        Side(int[] lines, int start, int end, int[] sides) {
            ids = new int[end - start];
            positions = new int[end - start];
            for (int index = start; index < end; index++) {
                if (sides[lines[index]] == 3) {  // keep IDs found on both sides
                    ids[size] = lines[index];
                    positions[size++] = index;
                }
            }
        }
    }

    // Myers search with two diagonal frontiers reused by every subproblem.
    private static class Myers {
        private final Side a;
        private final Side b;
        private final int[] matches;
        private final int[] forward;
        private final int[] backward;
        private final int center;
        private int splitA;
        private int splitB;

        Myers(Side a, Side b, int[] matches) {
            this.a = a;
            this.b = b;
            this.matches = matches;
            center = (a.size + b.size + 1) / 2;
            forward = new int[2 * center + 1];
            backward = new int[forward.length];
        }

        void match(int aStart, int aEnd, int bStart, int bEnd) {
            while (aStart < aEnd && bStart < bEnd && a.ids[aStart] == b.ids[bStart]) {
                saveMatch(aStart++, bStart++);
            }
            while (aStart < aEnd && bStart < bEnd && a.ids[aEnd - 1] == b.ids[bEnd - 1]) {
                saveMatch(--aEnd, --bEnd);
            }
            if (aStart == aEnd || bStart == bEnd) {
                return;
            }
            findMiddle(aStart, aEnd, bStart, bEnd);  // point where both searches meet
            int middleA = splitA;
            int middleB = splitB;
            match(aStart, middleA, bStart, middleB);  // solve the first half
            match(middleA, aEnd, middleB, bEnd);  // solve the second half
        }

        private void saveMatch(int aIndex, int bIndex) {
            matches[a.positions[aIndex]] = b.positions[bIndex];
        }

        // Split at the forward end of the middle snake where the shortest paths meet.
        private void findMiddle(int aStart, int aEnd, int bStart, int bEnd) {
            int limit = (aEnd - aStart + bEnd - bStart + 1) / 2;
            for (int distance = 0; distance <= limit; distance++) {  // try 0, 1, 2, ... edits
                if (advance(aStart, aEnd, bStart, bEnd, distance, false)  // from the start
                        || advance(aStart, aEnd, bStart, bEnd, distance, true)) {  // from the end
                    return;
                }
            }
            throw new IllegalStateException("Myers frontiers did not meet");
        }

        // Advance each reachable diagonal by one edit, then follow its equal lines.
        private boolean advance(int aStart, int aEnd, int bStart, int bEnd,
                                int distance, boolean reverse) {
            int aLength = aEnd - aStart;
            int bLength = bEnd - bStart;
            int[] frontier = reverse ? backward : forward;
            int[] opposite = reverse ? forward : backward;
            int oppositeDistance = reverse ? distance : distance - 1;
            int delta = aLength - bLength;
            boolean canMeet = oppositeDistance >= 0 && (delta & 1) == ((distance - oppositeDistance) & 1);
            int oppositeMin = minDiagonal(oppositeDistance, bLength);
            int oppositeMax = maxDiagonal(oppositeDistance, aLength);
            int previousMin = minDiagonal(distance - 1, bLength);
            int previousMax = maxDiagonal(distance - 1, aLength);
            int min = minDiagonal(distance, bLength);
            int max = maxDiagonal(distance, aLength);

            for (int diagonal = min; diagonal <= max; diagonal += 2) {
                int index = center + diagonal;
                int x = distance == 0 ? 0 : -1;
                if (distance > 0 && diagonal - 1 >= previousMin) {
                    int previousX = frontier[index - 1];
                    if (previousX >= 0 && previousX < aLength) {
                        x = previousX + 1;  // move right: delete a line
                    }
                }
                if (distance > 0 && diagonal + 1 <= previousMax) {
                    int previousX = frontier[index + 1];
                    if (previousX > x && previousX - (diagonal + 1) < bLength) {
                        x = previousX;  // move down: insert a line
                    }
                }
                if (x < 0) {
                    frontier[index] = -1;
                    continue;
                }
                int y = x - diagonal;
                while (x < aLength && y < bLength) {
                    int aIndex = reverse ? aEnd - x - 1 : aStart + x;
                    int bIndex = reverse ? bEnd - y - 1 : bStart + y;
                    if (a.ids[aIndex] != b.ids[bIndex]) {
                        break;
                    }
                    x++;  // diagonal: equal line, no cost
                    y++;
                }
                frontier[index] = x;  // farthest point on this diagonal

                int otherDiagonal = delta - diagonal;
                if (canMeet && otherDiagonal >= oppositeMin && otherDiagonal <= oppositeMax) {
                    int otherX = opposite[center + otherDiagonal];
                    if (otherX >= 0 && x >= aLength - otherX) {  // the two paths meet
                        splitA = aStart + (reverse ? otherX : x);
                        splitB = bStart + (reverse ? otherX - otherDiagonal : y);
                        return true;
                    }
                }
            }
            return false;
        }

        private static int minDiagonal(int distance, int bLength) {
            return Math.max(-distance, distance - 2 * bLength);
        }

        private static int maxDiagonal(int distance, int aLength) {
            return Math.min(distance, 2 * aLength - distance);
        }
    }
}

// One edit script line with its one-based positions on the applicable sides.
class DiffLine {
    public final char type;
    public final int oldNo;
    public final int newNo;
    public final String text;

    DiffLine(char type, int oldNo, int newNo, String text) {
        this.type = type;
        this.oldNo = oldNo;
        this.newNo = newNo;
        this.text = text;
    }
}

// Merges two variants by grouping their changes against a shared base.
public class Merge3 {
    // The half-open base and side ranges of one replacement, deletion, or insertion.
    private static class Change {
        final int baseStart;
        final int baseEnd;
        final int sideStart;
        final int sideEnd;

        Change(int baseStart, int baseEnd, int sideStart, int sideEnd) {
            this.baseStart = baseStart;
            this.baseEnd = baseEnd;
            this.sideStart = sideStart;
            this.sideEnd = sideEnd;
        }
    }

    public static DynamicArray<MergeChunk> merge(String[] base, String[] ours, String[] theirs) {
        DynamicArray<Change> ourChanges = changes(base, ours);  // our diff against the base
        DynamicArray<Change> theirChanges = changes(base, theirs);  // their diff against the base
        DynamicArray<MergeChunk> result = new DynamicArray<>();
        int ourIndex = 0;
        int theirIndex = 0;
        int position = 0;

        // Grow each region until a base line separates it from the remaining changes.
        while (ourIndex < ourChanges.size() || theirIndex < theirChanges.size()) {
            int start = Math.min(nextStart(ourChanges, ourIndex), nextStart(theirChanges, theirIndex));
            addStable(result, base, position, start);  // unchanged lines before it
            int end = start;
            int ourFirst = ourIndex;
            int theirFirst = theirIndex;
            int previousEnd;
            do {
                previousEnd = end;
                while (nextStart(ourChanges, ourIndex) <= end) {
                    end = Math.max(end, ourChanges.get(ourIndex++).baseEnd);
                }
                while (nextStart(theirChanges, theirIndex) <= end) {
                    end = Math.max(end, theirChanges.get(theirIndex++).baseEnd);
                }
            } while (end != previousEnd);  // until the region stops growing

            if (ourFirst == ourIndex) {  // only they changed it
                result.add(new MergeChunk(apply(base, theirs, start, end, theirChanges, theirFirst, theirIndex)));
            } else if (theirFirst == theirIndex) {  // only we changed it
                result.add(new MergeChunk(apply(base, ours, start, end, ourChanges, ourFirst, ourIndex)));
            } else {
                String[] ourLines = apply(base, ours, start, end, ourChanges, ourFirst, ourIndex);
                String[] theirLines = apply(base, theirs, start, end, theirChanges, theirFirst, theirIndex);
                if (sameLines(ourLines, theirLines)) {  // both made the same change
                    result.add(new MergeChunk(ourLines));
                } else {  // conflict: the user decides
                    result.add(new MergeChunk(slice(base, start, end), ourLines, theirLines));
                }
            }
            position = end;
        }
        addStable(result, base, position, base.length);
        return result;
    }

    private static DynamicArray<Change> changes(String[] base, String[] side) {
        int[] matches = Diff.match(base, side);  // reuses the diff algorithm
        DynamicArray<Change> changes = new DynamicArray<>();
        int baseStart = 0;
        int sideStart = 0;
        for (int baseEnd = 0; baseEnd <= base.length; baseEnd++) {
            int sideEnd = baseEnd == base.length ? side.length : matches[baseEnd];
            if (sideEnd >= 0) {
                if (baseStart != baseEnd || sideStart != sideEnd) {
                    changes.add(new Change(baseStart, baseEnd, sideStart, sideEnd));
                }
                baseStart = baseEnd + 1;
                sideStart = sideEnd + 1;
            }
        }
        return changes;
    }

    private static int nextStart(DynamicArray<Change> changes, int index) {
        return index < changes.size() ? changes.get(index).baseStart : Integer.MAX_VALUE;
    }

    // Rebuild a side's version of a region, including its unchanged gaps.
    private static String[] apply(String[] base, String[] side, int start, int end,
                                  DynamicArray<Change> changes, int first, int last) {
        int length = end - start;
        for (int index = first; index < last; index++) {
            Change change = changes.get(index);
            length += (change.sideEnd - change.sideStart) - (change.baseEnd - change.baseStart);
        }
        String[] lines = new String[length];
        int position = 0;
        for (int index = first; index < last; index++) {
            Change change = changes.get(index);
            int stableLength = change.baseStart - start;
            System.arraycopy(base, start, lines, position, stableLength);
            position += stableLength;
            int changedLength = change.sideEnd - change.sideStart;
            System.arraycopy(side, change.sideStart, lines, position, changedLength);
            position += changedLength;
            start = change.baseEnd;
        }
        System.arraycopy(base, start, lines, position, end - start);
        return lines;
    }

    private static void addStable(DynamicArray<MergeChunk> result, String[] base, int start, int end) {
        if (start < end) {
            result.add(new MergeChunk(slice(base, start, end)));
        }
    }

    private static String[] slice(String[] lines, int start, int end) {
        String[] slice = new String[end - start];
        System.arraycopy(lines, start, slice, 0, slice.length);
        return slice;
    }

    private static boolean sameLines(String[] a, String[] b) {
        if (a.length != b.length) {
            return false;
        }
        for (int index = 0; index < a.length; index++) {
            if (!a[index].equals(b[index])) {
                return false;
            }
        }
        return true;
    }
}

// A merged region or the three versions of a conflicting region.
class MergeChunk {
    public final boolean conflict;
    public final String[] merged;
    public final String[] base;
    public final String[] ours;
    public final String[] theirs;

    MergeChunk(String[] merged) {
        conflict = false;
        this.merged = merged;
        base = null;
        ours = null;
        theirs = null;
    }

    MergeChunk(String[] base, String[] ours, String[] theirs) {
        conflict = true;
        merged = null;
        this.base = base;
        this.ours = ours;
        this.theirs = theirs;
    }
}

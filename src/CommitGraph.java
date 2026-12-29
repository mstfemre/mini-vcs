// Loads commits in parent order and answers ancestry queries without a repository.
public final class CommitGraph {
    public static int lastVisited;

    private final ObjectStore store;
    private final HashMap<Commit> commits = new HashMap<>();
    private int loaded;
    private long discards;

    public CommitGraph(ObjectStore store) {
        this.store = store;
        refresh();
    }

    public Commit add(String treeId, Commit[] parents, String author, long time, String message) {
        refresh();
        for (Commit parent : parents) {
            if (parent == null || commits.get(parent.id) != parent) throw new VcsException("unknown commit parent");
        }
        String id = store.put("commit", Commit.serialize(treeId, parents, author, time, message));
        return get(id);
    }

    public Commit get(String id) {
        refresh();
        return id == null ? null : commits.get(id);
    }

    private void refresh() {
        if (discards != store.commitDiscards()) {
            for (String id : commits.keys()) {
                if (!store.contains(id)) commits.remove(id);
            }
            discards = store.commitDiscards();
            loaded = 0;
        }
        while (loaded < store.commitCount()) {
            String id = store.commitId(loaded);
            if (!commits.containsKey(id)) commits.put(id, Commit.parse(id, store.get(id), commits));
            loaded++;
        }
    }

    public Commit findByPrefix(String prefix) {
        lastVisited = 0;
        if (prefix == null || prefix.length() < 4 || prefix.length() > 64) throw unknown(prefix);
        for (int i = 0; i < prefix.length(); i++) {
            if (!ObjectStore.isHex(prefix.charAt(i))) throw unknown(prefix);
        }
        refresh();
        if (prefix.length() == 64) {
            lastVisited = 1;
            Commit result = commits.get(prefix);
            if (result == null) throw unknown(prefix);
            return result;
        }

        String match = null;
        for (int i = 0; i < store.commitCount(); i++) {
            String id = store.commitId(i);
            lastVisited++;
            if (id.startsWith(prefix)) {
                if (match != null) throw new VcsException("ambiguous commit prefix " + prefix);
                match = id;
            }
        }
        if (match == null) throw unknown(prefix);
        return commits.get(match);
    }

    public static Commit ancestor(Commit commit, int steps) {
        lastVisited = 0;
        if (commit == null || steps < 0 || steps > commit.depth) return null;
        return firstParentAtDepth(commit, commit.depth - steps);
    }

    public static Commit atDepth(Commit commit, int depth) {
        lastVisited = 0;
        return firstParentAtDepth(commit, depth);
    }

    private static Commit firstParentAtDepth(Commit commit, int depth) {
        if (commit == null || depth < 0 || depth > commit.depth) return null;
        while (commit.depth > depth) {  // jump unless it passes the target
            lastVisited++;
            commit = commit.jump.depth >= depth ? commit.jump : commit.parents[0];
        }
        lastVisited++;
        return commit;
    }

    public static boolean isAncestor(Commit a, Commit b) {
        lastVisited = 0;
        if (a == null || b == null) return false;
        lastVisited = 1;
        if (a == b) return true;
        if (a.generation >= b.generation) return false;  // an ancestor has a smaller generation
        if (firstParentAtDepth(b, a.depth) == a) return true;  // fast path, O(log V)
        if (b.linear) return false;  // no merges: the answer is final

        // Parents below the target generation cannot lead back to it.
        Stack<Commit> todo = new Stack<>();  // depth-first search for merged history
        HashMap<Commit> seen = new HashMap<>();
        todo.push(b);
        seen.put(b.id, b);  // mark as visited
        while (!todo.isEmpty()) {
            Commit next = todo.pop();
            lastVisited++;
            for (Commit parent : next.parents) {
                if (parent == a) return true;
                if (parent.generation > a.generation && !seen.containsKey(parent.id)) {
                    seen.put(parent.id, parent);
                    todo.push(parent);
                }
            }
        }
        return false;
    }

    public static Commit commonAncestor(Commit a, Commit b) {
        lastVisited = 0;
        if (a == null || b == null) return null;
        if (a == b) {
            lastVisited = 1;
            return a;
        }
        if (a.linear && b.linear) return linearCommonAncestor(a, b);  // no merges: O(log V)

        // Every child is popped before its parents, so both colours arrive before a parent is popped.
        MaxHeap<Commit> todo = new MaxHeap<>(generationOrder());  // largest generation first
        HashMap<Integer> colours = new HashMap<>();
        todo.add(a);
        todo.add(b);
        colours.put(a.id, 1);  // 1 = reached from a
        colours.put(b.id, 2);  // 2 = reached from b
        while (!todo.isEmpty()) {
            Commit next = todo.poll();
            lastVisited++;
            int colour = colours.get(next.id);
            if (colour == 3) return next;  // 3 = reached from both sides
            for (Commit parent : next.parents) {
                Integer old = colours.get(parent.id);
                if (old == null) {
                    todo.add(parent);
                    colours.put(parent.id, colour);  // pass the mark to the parent
                } else {
                    colours.put(parent.id, old | colour);  // combine the marks
                }
            }
        }
        return null;
    }

    private static Order<Commit> generationOrder() {
        return new Order<Commit>() {
            @Override
            public boolean before(Commit a, Commit b) {
                if (a.generation != b.generation) return a.generation < b.generation;
                if (a.time != b.time) return a.time < b.time;
                return a.id.compareTo(b.id) < 0;
            }
        };
    }

    // Equal-depth jumps span the same distance. If they meet, step back one parent.
    private static Commit linearCommonAncestor(Commit a, Commit b) {
        if (a.depth > b.depth) a = firstParentAtDepth(a, b.depth);  // bring both to the same depth
        if (b.depth > a.depth) b = firstParentAtDepth(b, a.depth);
        while (a != b && a.depth > 0) {
            lastVisited += 2;
            if (a.jump != b.jump) {  // still different: safe to jump
                a = a.jump;
                b = b.jump;
            } else {
                a = a.parents[0];  // go back one parent
                b = b.parents[0];
            }
        }
        lastVisited += 2;
        return a == b ? a : null;
    }

    private static VcsException unknown(String prefix) {
        return new VcsException("unknown commit " + prefix);
    }
}

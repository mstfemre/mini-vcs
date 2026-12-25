// Orders graph traversal so every child is processed before any of its parents.
final class CommitOrder implements Order<Commit> {
    public boolean before(Commit a, Commit b) {
        if (a.generation != b.generation) return a.generation < b.generation;
        if (a.time != b.time) return a.time < b.time;
        return a.id.compareTo(b.id) < 0;
    }
}

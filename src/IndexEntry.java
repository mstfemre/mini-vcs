// Holds the tracked, staged, and cached content state for one workspace path.
public final class IndexEntry {
    public final String path;
    public String headId;
    public String stagedId;
    public boolean stagedDelete;
    public String cachedId;
    public long cachedSize;
    public long cachedMtime;

    public IndexEntry(String path) {
        this.path = path;
    }

    public IndexEntry copy() {
        IndexEntry copy = new IndexEntry(path);
        copy.headId = headId;
        copy.stagedId = stagedId;
        copy.stagedDelete = stagedDelete;
        copy.cachedId = cachedId;
        copy.cachedSize = cachedSize;
        copy.cachedMtime = cachedMtime;
        return copy;
    }
}

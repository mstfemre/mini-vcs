// A named blob or subtree in one directory.
public final class TreeEntry {
    public final String type;
    public final String id;
    public final String name;

    public TreeEntry(String type, String id, String name) {
        this.type = type;
        this.id = id;
        this.name = name;
    }

    public boolean isTree() {
        return type.equals("tree");
    }
}

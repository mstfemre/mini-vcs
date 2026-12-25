// A file's blob IDs before and after a change, with null for an absent file.
public final class FileChange {
    public final String path;
    public final String oldId;
    public final String newId;

    public FileChange(String path, String oldId, String newId) {
        this.path = path;
        this.oldId = oldId;
        this.newId = newId;
    }
}

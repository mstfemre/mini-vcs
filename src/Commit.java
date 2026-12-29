import java.nio.charset.StandardCharsets;

// Stores a commit and its first-parent navigation metadata.
public final class Commit {
    public final String id;
    public final String treeId;
    public final Commit[] parents;
    public final String author;
    public final long time;
    public final String message;
    public final int generation;
    public final int depth;
    public final Commit jump;
    public final boolean linear;

    Commit(String id, String treeId, Commit[] parents, String author, long time, String message) {
        this.id = id;
        this.treeId = treeId;
        this.parents = parents.clone();
        this.author = author;
        this.time = time;
        this.message = message;

        int maxGeneration = 0;
        for (Commit parent : parents) maxGeneration = Math.max(maxGeneration, parent.generation);
        generation = maxGeneration + 1;  // always larger than every parent
        if (parents.length == 0) {
            depth = 0;
            jump = this;
            linear = true;
        } else {
            Commit first = parents[0];
            depth = first.depth + 1;  // distance to the first commit
            linear = parents.length == 1 && first.linear;  // no merge in its history
            jump = first.depth - first.jump.depth == first.jump.depth - first.jump.jump.depth
                    ? first.jump.jump : first;  // longer jump, or just the parent
        }
    }

    static byte[] serialize(String treeId, Commit[] parents, String author, long time, String message) {
        if (!ObjectStore.isId(treeId) || parents.length > 2) throw new VcsException("invalid commit");
        StringBuilder text = new StringBuilder("tree ").append(treeId).append('\n');
        for (Commit parent : parents) text.append("parent ").append(parent.id).append('\n');
        text.append("author ").append(Text.escape(author)).append('\n');
        text.append("time ").append(time).append("\n\n").append(message);
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    static Commit parse(String id, StoredObject object, HashMap<Commit> commits) {
        String text = Text.decode(object.buf, object.off, object.len, "invalid commit " + id);
        int end = text.indexOf('\n');
        if (end < 0 || !text.startsWith("tree ")) throw invalid(id);
        String treeId = text.substring(5, end);
        if (!ObjectStore.isId(treeId)) throw invalid(id);

        Commit[] parents = new Commit[2];
        int parentCount = 0;
        int start = end + 1;
        while (text.startsWith("parent ", start)) {
            end = text.indexOf('\n', start);
            if (end < 0 || parentCount == parents.length) throw invalid(id);
            String parentId = text.substring(start + 7, end);
            Commit parent = commits.get(parentId);
            if (parent == null) throw new VcsException("missing parent " + parentId + " of commit " + id);
            parents[parentCount++] = parent;
            start = end + 1;
        }

        end = text.indexOf('\n', start);
        if (end < 0 || !text.startsWith("author ", start)) throw invalid(id);
        String authorField = text.substring(start + 7, end);
        String author = Text.unescape(authorField);
        if (!Text.escape(author).equals(authorField)) throw invalid(id);

        start = end + 1;
        end = text.indexOf('\n', start);
        if (end < 0 || end + 1 == text.length() || text.charAt(end + 1) != '\n'
                || !text.startsWith("time ", start)) throw invalid(id);
        long time;
        try {
            time = Long.parseLong(text.substring(start + 5, end));
        } catch (NumberFormatException e) {
            throw invalid(id);
        }
        Commit[] resultParents = new Commit[parentCount];
        System.arraycopy(parents, 0, resultParents, 0, parentCount);
        return new Commit(id, treeId, resultParents, author, time, text.substring(end + 2));
    }

    private static VcsException invalid(String id) {
        return new VcsException("invalid commit " + id);
    }
}

// Reads file versions from commit trees and formats commit identifiers.
final class FileVersions {
    static String tree(Commit commit) {
        return commit == null ? null : commit.treeId;
    }

    static String blob(ObjectStore store, Commit commit, String path) {
        TreeEntry entry = Trees.find(store, tree(commit), path);
        return entry == null || entry.isTree() ? null : entry.id;
    }

    static String[] lines(ObjectStore store, String id) {
        if (id == null) return new String[0];
        StoredObject blob = store.get(id);
        if (!blob.type.equals("blob")) throw new VcsException("expected a blob: " + id);
        return Lines.split(blob.buf, blob.off, blob.len);
    }

    static String shortId(Commit commit) {
        return commit.id.substring(0, 8);
    }

    static String subject(Commit commit) {
        int end = commit.message.indexOf('\n');
        return end < 0 ? commit.message : commit.message.substring(0, end);
    }
}

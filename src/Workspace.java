import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;

// Applies checked working-file edits and journals their inverse until state is saved.
public final class Workspace {
    private final Path root;
    private final ObjectStore store;

    public Workspace(Path root, ObjectStore store) {
        this.root = root.toAbsolutePath().normalize();
        this.store = store;
    }

    String relative(String input) {
        if (input == null || input.isEmpty()) throw new VcsException("missing workspace path");
        try {
            Path path = Path.of(input);
            for (Path name : path) {
                if (name.toString().equals("..")) throw new VcsException("invalid workspace path: " + input);
            }
            path = root.resolve(path).normalize();
            if (!path.startsWith(root)) throw new VcsException("invalid workspace path: " + input);
            StringBuilder result = new StringBuilder();
            for (Path name : root.relativize(path)) {
                if (result.length() > 0) result.append('/');
                result.append(name);
            }
            return result.length() == 0 ? "." : result.toString();
        } catch (InvalidPathException e) {
            throw new VcsException("invalid workspace path: " + input);
        }
    }

    static void validatePath(String path) {
        for (String name : Trees.pathParts(path)) {
            if (name.equals(".mvcs") || File.separatorChar == '\\' && name.indexOf('\\') >= 0) {
                throw new VcsException("invalid workspace path: " + path);
            }
        }
        try {
            if (Path.of(path).getRoot() != null) throw new VcsException("invalid workspace path: " + path);
        } catch (InvalidPathException e) {
            throw new VcsException("invalid workspace path: " + path);
        }
    }

    public void apply(DynamicArray<FileChange> changes) {
        apply(changes, null);
    }

    void apply(DynamicArray<FileChange> changes, Runnable publish) {
        DynamicArray<Edit> edits = new DynamicArray<>();
        DynamicArray<Inverse> journal = new DynamicArray<>();
        try {
            prepare(changes, edits);
            for (int i = 0; i < edits.size(); i++) remove(edits.get(i), journal);
            for (int i = 0; i < edits.size(); i++) write(edits.get(i), journal);
            if (publish != null) publish.run();
        } catch (IOException | RuntimeException failure) {
            rollback(journal);
            if (failure instanceof RuntimeException runtime) throw runtime;
            throw new VcsException("cannot update workspace: " + failure.getMessage());
        }
    }

    // Check the workspace against the source side and allow only directories cleared by the deletes.
    private void prepare(DynamicArray<FileChange> changes, DynamicArray<Edit> edits) throws IOException {
        HashMap<Edit> byPath = new HashMap<>();
        for (int i = 0; i < changes.size(); i++) {
            FileChange change = changes.get(i);
            validatePath(change.path);
            Edit edit = new Edit(change.path, root.resolve(change.path), blob(change.oldId), blob(change.newId));
            if (byPath.containsKey(edit.name)) throw new VcsException("duplicate file change: " + edit.name);
            byPath.put(edit.name, edit);
            edits.add(edit);
        }
        for (int i = 0; i < edits.size(); i++) {
            Edit edit = edits.get(i);
            BasicFileAttributes current = checkParents(edit, byPath) ? attributes(edit.path) : null;
            if (edit.before != null) {
                if (current == null || !current.isRegularFile() || !matches(edit)) throw changed(edit.path);
                edit.mtime = current.lastModifiedTime();
            } else if (current != null && (!current.isDirectory() || !cleared(edit.path, byPath))) {
                throw obstructed(edit.path);
            }
        }
    }

    private boolean checkParents(Edit edit, HashMap<Edit> changes) throws IOException {
        if (edit.path.getParent().equals(root)) return true;
        Path current = root;
        for (Path name : root.relativize(edit.path.getParent())) {
            current = current.resolve(name);
            BasicFileAttributes info = attributes(current);
            if (info == null) return false;
            if (info.isDirectory()) continue;
            Edit parent = changes.get(relative(current.toString()));
            if (edit.before == null && info.isRegularFile()
                    && parent != null && parent.before != null && parent.after == null) return false;
            throw obstructed(current);
        }
        return true;
    }

    private boolean cleared(Path dir, HashMap<Edit> changes) throws IOException {
        File[] children = dir.toFile().listFiles();
        if (children == null) throw new IOException("cannot list " + dir);
        if (children.length == 0) return false;
        for (File child : children) {
            Path path = child.toPath();
            BasicFileAttributes info = attributes(path);
            if (info != null && info.isDirectory()) {
                if (!cleared(path, changes)) return false;
            } else {
                Edit edit = changes.get(relative(path.toString()));
                if (edit == null || edit.before == null || edit.after != null) return false;
            }
        }
        return true;
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    private static boolean matches(Edit edit) throws IOException {
        byte[] bytes = Files.readAllBytes(edit.path);
        StoredObject blob = edit.before;
        if (bytes.length != blob.len) return false;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] != blob.buf[blob.off + i]) return false;
        }
        return true;
    }

    private StoredObject blob(String id) {
        if (id == null) return null;
        StoredObject object = store.get(id);
        if (!object.type.equals("blob")) throw new VcsException("expected a blob: " + id);
        return object;
    }

    private void remove(Edit edit, DynamicArray<Inverse> journal) throws IOException {
        if (edit.before == null) return;
        Files.delete(edit.path);
        journal.add(new Inverse(edit.path, edit.before, edit.mtime, false, true));
        if (edit.after != null) return;
        for (Path dir = edit.path.getParent(); !dir.equals(root); dir = dir.getParent()) {
            try {
                Files.delete(dir);
            } catch (DirectoryNotEmptyException e) {
                break;
            }
            journal.add(new Inverse(dir, null, null, true, true));
        }
    }

    private void write(Edit edit, DynamicArray<Inverse> journal) throws IOException {
        if (edit.after == null) return;
        makeParents(edit.path.getParent(), journal);
        try (OutputStream out = Files.newOutputStream(edit.path, StandardOpenOption.CREATE_NEW)) {
            journal.add(new Inverse(edit.path, null, null, false, false));
            out.write(edit.after.buf, edit.after.off, edit.after.len);
        }
    }

    private void makeParents(Path dir, DynamicArray<Inverse> journal) throws IOException {
        if (dir.equals(root) || Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return;
        makeParents(dir.getParent(), journal);
        Files.createDirectory(dir);
        journal.add(new Inverse(dir, null, null, true, false));
    }

    private static void rollback(DynamicArray<Inverse> journal) {
        IOException failure = null;
        for (int i = journal.size() - 1; i >= 0; i--) {
            try {
                journal.get(i).apply();
            } catch (IOException e) {
                failure = e;
            }
        }
        if (failure != null) throw new VcsException("cannot restore workspace: " + failure.getMessage());
    }

    private VcsException changed(Path path) {
        return new VcsException("working file changed: " + relative(path.toString()));
    }

    private VcsException obstructed(Path path) {
        return new VcsException("untracked file or directory would be overwritten: " + relative(path.toString()));
    }

    private static final class Edit {
        final String name;
        final Path path;
        final StoredObject before;
        final StoredObject after;
        FileTime mtime;

        Edit(String name, Path path, StoredObject before, StoredObject after) {
            this.name = name;
            this.path = path;
            this.before = before;
            this.after = after;
        }
    }

    private static final class Inverse {
        final Path path;
        final StoredObject blob;
        final FileTime mtime;
        final boolean directory;
        final boolean recreate;

        Inverse(Path path, StoredObject blob, FileTime mtime, boolean directory, boolean recreate) {
            this.path = path;
            this.blob = blob;
            this.mtime = mtime;
            this.directory = directory;
            this.recreate = recreate;
        }

        void apply() throws IOException {
            if (!recreate) Files.delete(path);
            else if (directory) Files.createDirectory(path);
            else {
                try (OutputStream out = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)) {
                    out.write(blob.buf, blob.off, blob.len);
                }
                Files.setLastModifiedTime(path, mtime);
            }
        }
    }
}

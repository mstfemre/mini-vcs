import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

// Resolves command paths from the caller's directory and guards workspace writes.
final class CliPaths {
    static Path from(Path directory, String input) {
        if (input.isEmpty()) throw new VcsException("missing path");
        try {
            return directory.resolve(input);
        } catch (InvalidPathException e) {
            throw new VcsException("invalid path: " + input);
        }
    }

    static String relative(Repository repo, Path directory, String input) {
        Path path = from(directory, input);
        int start = path.startsWith(repo.root()) ? repo.root().getNameCount() : 0;
        Path metadata = path.getFileSystem().getPath(".mvcs");
        for (int i = start; i < path.getNameCount(); i++) {
            if (path.getName(i).equals(metadata)) throw new VcsException("invalid workspace path: " + input);
        }
        Path normalized = path.normalize();
        if (!normalized.startsWith(repo.root())) throw new VcsException("path is outside the repository: " + input);
        return new Workspace(repo.root(), repo.objects()).relative(normalized.toString());
    }

    static void write(Repository repo, Path directory, String input, String text) {
        String relative = relative(repo, directory, input);
        Path path = repo.root().resolve(relative).normalize();
        if (path.equals(repo.root())) throw new VcsException("expected a file path: " + input);
        checkWritePath(repo.root(), from(directory, input), input);
        String content = unescape(text);
        if (content.indexOf(0) >= 0) throw new VcsException("not a text file: " + relative);
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new VcsException("not a regular file: " + input);
        }
        try {
            Files.createDirectories(path.getParent());
            Path temporary = Files.createTempFile(path.getParent(), ".mvcs-write-", ".tmp");
            try {
                Files.writeString(temporary, content);
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException e) {
            throw new VcsException("cannot write " + input + ": " + e.getMessage());
        }
    }

    private static void checkWritePath(Path root, Path path, String input) {
        if (!path.startsWith(root)) throw new VcsException("path is outside the repository: " + input);
        Path current = root;
        for (int i = root.getNameCount(); i < path.getNameCount(); i++) {
            current = current.resolve(path.getName(i)).normalize();
            if (!current.startsWith(root)) throw new VcsException("path is outside the repository: " + input);
            if (Files.isSymbolicLink(current)) throw new VcsException("cannot write through a symbolic link: " + input);
        }
    }

    private static String unescape(String text) {
        StringBuilder content = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                char next = text.charAt(i + 1);
                if (next == 'n' || next == '\\') {
                    c = next == 'n' ? '\n' : '\\';
                    i++;
                }
            }
            content.append(c);
        }
        return content.toString();
    }
}

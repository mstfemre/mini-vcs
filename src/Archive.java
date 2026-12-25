import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

// Transfers repository state and objects in a single checksummed text file.
public final class Archive {
    private static final String HEADER = "MVCS-ARCHIVE 1";
    private static final byte[] EMPTY = new byte[0];
    private static final String STATE = "state.txt";
    private static final String OBJECTS = "objects.txt";

    public static void save(Repository repo, Path file) {
        try {
            Path destination = file.toAbsolutePath();
            if (destination.getParent() == null) throw new VcsException("expected an archive file: " + file);
            Path parent = destination.getParent().toRealPath();
            Path metadata = repo.root().resolve(".mvcs");
            if (parent.startsWith(metadata) || parent.resolve(destination.getFileName()).equals(metadata)) {
                throw new VcsException("cannot save an archive inside repository metadata");
            }
            byte[] state = Files.readAllBytes(metadata.resolve(STATE));
            byte[] objects = Files.readAllBytes(metadata.resolve(OBJECTS));
            Path temporary = Files.createTempFile(parent, ".mvcs-save-", ".tmp");
            try {
                try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(temporary))) {
                    writeLine(out, HEADER);
                    writeBlock(out, state);
                    writeBlock(out, objects);
                }
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException e) {
            throw new VcsException("cannot save archive: " + e.getMessage());
        }
    }

    public static void load(Path directory, Path file) {
        try {
            Path root = directory.toRealPath();
            for (Path path = root; path != null; path = path.getParent()) {
                if (!Files.notExists(path.resolve(".mvcs"), LinkOption.NOFOLLOW_LINKS)) {
                    throw new VcsException("cannot load into an existing repository: " + path);
                }
            }
            if (!Files.isRegularFile(file)) throw new VcsException("not an archive file: " + file);
            loadInto(root, file);
        } catch (IOException e) {
            throw new VcsException("cannot load archive: " + e.getMessage());
        }
    }

    // Publish metadata only after the workspace transaction has written every tracked file.
    private static void loadInto(Path root, Path file) throws IOException {
        Path temporary = Files.createTempDirectory(root, ".mvcs-load-");
        Path metadata = temporary.resolve(".mvcs");
        try {
            Files.createDirectory(metadata);
            byte[] objects;
            try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
                long size = Files.size(file);
                if (!HEADER.equals(readLine(in))) throw damaged("invalid header");
                Files.write(metadata.resolve(STATE), readBlock(in, size));
                objects = readBlock(in, size);
                if (in.read() != -1) throw damaged("unexpected trailing data");
                Files.write(metadata.resolve(OBJECTS), objects);
            }
            Repository repo = Repository.open(temporary);
            verifyObjects(repo.objects(), objects);
            DynamicArray<FileChange> changes = new DynamicArray<>();
            for (String path : repo.indexedPaths()) {
                IndexEntry entry = repo.entry(path);
                String id = entry.stagedId == null ? entry.headId : entry.stagedId;
                if (!entry.stagedDelete && id != null) changes.add(new FileChange(path, null, id));
            }
            new Workspace(root, repo.objects()).apply(changes, new Runnable() {
                public void run() {
                    try {
                        Files.move(metadata, root.resolve(".mvcs"));
                    } catch (IOException e) {
                        throw new VcsException("cannot install repository metadata: " + e.getMessage());
                    }
                }
            });
        } finally {
            Files.deleteIfExists(metadata.resolve(STATE));
            Files.deleteIfExists(metadata.resolve(OBJECTS));
            Files.deleteIfExists(metadata);
            Files.delete(temporary);
        }
    }

    // The ordinary object reader tolerates a crash tail. An archive must contain complete records.
    private static void verifyObjects(ObjectStore store, byte[] bytes) {
        store.verifyAll();
        for (int start = 0; start < bytes.length;) {
            int space = start;
            while (space < bytes.length && bytes[space] != ' ') space++;
            if (bytes.length - space <= 65) throw damaged("incomplete object record");
            String id = new String(bytes, space + 1, 64, StandardCharsets.US_ASCII);
            if (!store.contains(id)) throw damaged("incomplete object record");
            StoredObject object = store.get(id);
            if (object.off <= space + 65) throw damaged("incomplete object record");
            start = object.off + object.len + 1;
        }
    }

    private static void writeBlock(OutputStream out, byte[] bytes) throws IOException {
        writeLine(out, bytes.length + " " + checksum(bytes));
        out.write(bytes);
    }

    private static byte[] readBlock(InputStream in, long size) throws IOException {
        String line = readLine(in);
        int space = line.indexOf(' ');
        if (space <= 0) throw damaged("invalid section header");
        String expected = line.substring(space + 1);
        if (!ObjectStore.isId(expected)) throw damaged("invalid section checksum");
        int length;
        try {
            length = Integer.parseInt(line.substring(0, space));
        } catch (NumberFormatException e) {
            throw damaged("invalid section length");
        }
        if (length < 0 || length > size || !line.substring(0, space).equals(Integer.toString(length))) {
            throw damaged("invalid section length");
        }
        byte[] bytes = in.readNBytes(length);
        if (bytes.length != length) throw damaged("truncated section");
        if (!expected.equals(checksum(bytes))) throw damaged("section checksum mismatch");
        return bytes;
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        for (int c; (c = in.read()) != '\n';) {
            if (c == -1) throw damaged("truncated header");
            if (c < 32 || c > 126 || line.length() == 80) throw damaged("invalid header line");
            line.append((char) c);
        }
        return line.toString();
    }

    private static void writeLine(OutputStream out, String value) throws IOException {
        out.write(value.getBytes(StandardCharsets.US_ASCII));
        out.write('\n');
    }

    private static String checksum(byte[] bytes) {
        return Sha256.hex(EMPTY, bytes, 0, bytes.length);
    }

    private static VcsException damaged(String reason) {
        return new VcsException("archive is damaged: " + reason);
    }
}

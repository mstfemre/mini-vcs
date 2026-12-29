import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

// Indexes an append-only object file and buffers new records until flush.
public final class ObjectStore {
    private final Path file;
    private final HashMap<StoredObject> objects = new HashMap<>();
    private final DynamicArray<String> pending = new DynamicArray<>();
    private final DynamicArray<String> commits = new DynamicArray<>();
    private int savedCommits;
    private long commitDiscards;
    private long validLength;

    public ObjectStore(Path file) {
        this.file = file;
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (NoSuchFileException e) {
            return;
        } catch (IOException e) {
            throw new VcsException("cannot read object store: " + e.getMessage());
        }
        load(bytes);
    }

    // A cut-off header is recoverable only if its bytes form a valid header prefix.
    private void load(byte[] bytes) {
        int start = 0;
        while (start < bytes.length) {
            int position = start;
            String type = switch (bytes[start]) {
                case 'b' -> "blob";
                case 't' -> "tree";
                case 'c' -> "commit";
                default -> throw damaged(start);
            };
            String typeField = type + " ";
            for (int i = 0; i < typeField.length() && position < bytes.length; i++) {
                if (bytes[position++] != typeField.charAt(i)) throw damaged(start);
            }
            if (position == bytes.length) break;

            int idStart = position;
            for (int i = 0; i < 64 && position < bytes.length; i++) {
                if (!isHex(bytes[position++])) throw damaged(start);
            }
            if (position == bytes.length) break;
            if (bytes[position++] != ' ') throw damaged(start);

            int length = 0;
            int digitStart = position;
            while (position < bytes.length && bytes[position] != '\n') {
                int digit = bytes[position++] - '0';
                if (digit < 0 || digit > 9 || length > (Integer.MAX_VALUE - digit) / 10) {
                    throw damaged(start);
                }
                length = length * 10 + digit;
            }
            if (position == bytes.length) break;
            if (position == digitStart) throw damaged(start);
            position++;
            if (length >= bytes.length - position) break;
            if (bytes[position + length] != '\n') throw damaged(start);

            String id = new String(bytes, idStart, 64, StandardCharsets.US_ASCII);
            if (objects.containsKey(id)) throw damaged(start);
            objects.put(id, new StoredObject(type, bytes, position, length, false));
            if (type.equals("commit")) commits.add(id);
            start = position + length + 1;
        }
        validLength = start;
        savedCommits = commits.size();
    }

    public String put(String type, byte[] bytes) {
        String id = hash(type, bytes, 0, bytes.length);  // the ID is the SHA-256 of the content
        if (objects.containsKey(id)) {  // same content is stored only once
            get(id);  // also checks the stored copy
        } else {
            objects.put(id, new StoredObject(type, bytes.clone(), 0, bytes.length, true));
            pending.add(id);  // written to disk by flush
            if (type.equals("commit")) commits.add(id);
        }
        return id;
    }

    public StoredObject get(String id) {
        StoredObject object = id == null ? null : objects.get(id);
        if (object == null) throw new VcsException("unknown object " + id);
        if (!verify(id, object)) {  // detects altered content
            throw new VcsException("object " + id.substring(0, 8)
                    + " was altered: stored content does not match its identifier");
        }
        return object;
    }

    public void flush() {
        flush(null);
    }

    // Keep the old tail until the repository has published the state that names the new objects.
    void flush(Runnable publish) {
        if (pending.size() == 0) {
            if (publish != null) publish.run();
            return;
        }
        boolean existed = !Files.notExists(file);
        byte[] oldTail = null;
        long end;
        try {
            try (RandomAccessFile output = new RandomAccessFile(file.toFile(), "rw")) {
                output.seek(validLength);
                long tailLength = output.length() - validLength;
                if (tailLength < 0 || tailLength > Integer.MAX_VALUE) throw new IOException("invalid object store length");
                byte[] tail = new byte[(int) tailLength];
                output.readFully(tail);
                oldTail = tail;
                output.seek(validLength);
                for (int i = 0; i < pending.size(); i++) {
                    String id = pending.get(i);
                    StoredObject object = objects.get(id);
                    output.writeBytes(object.type + " " + id + " " + object.len + "\n");
                    output.write(object.buf, object.off, object.len);
                    output.write('\n');
                }
                end = output.getFilePointer();
                if (oldTail.length != 0) output.setLength(end);
            }
            if (publish != null) publish.run();
        } catch (IOException | RuntimeException failure) {
            if (oldTail != null) restoreTail(existed, oldTail);
            if (failure instanceof RuntimeException runtime) throw runtime;
            throw new VcsException("cannot write object store: " + failure.getMessage());
        }
        validLength = end;
        pending.clear();
        savedCommits = commits.size();
    }

    private void restoreTail(boolean existed, byte[] tail) {
        try {
            if (!existed) {
                Files.delete(file);
                return;
            }
            try (RandomAccessFile output = new RandomAccessFile(file.toFile(), "rw")) {
                output.seek(validLength);
                output.write(tail);
                output.setLength(validLength + tail.length);
            }
        } catch (IOException e) {
            throw new VcsException("cannot restore object store: " + e.getMessage());
        }
    }

    public void discardPending() {
        for (int i = 0; i < pending.size(); i++) objects.remove(pending.get(i));
        pending.clear();
        if (commits.size() > savedCommits) commitDiscards++;
        while (commits.size() > savedCommits) commits.removeLast();
    }

    public int verifyAll() {
        String[] ids = objects.keys();  // every object is checked
        Sorter.sort(ids);
        StringBuilder bad = new StringBuilder();
        for (String id : ids) {
            if (!verify(id, objects.get(id))) {
                if (bad.length() != 0) bad.append(", ");
                bad.append(id);
            }
        }
        if (bad.length() != 0) throw new VcsException("altered objects: " + bad);
        return ids.length;
    }

    boolean contains(String id) {
        return objects.containsKey(id);
    }

    int commitCount() {
        return commits.size();
    }

    String commitId(int index) {
        return commits.get(index);
    }

    long commitDiscards() {
        return commitDiscards;
    }

    static boolean isId(String id) {
        if (id == null || id.length() != 64) return false;
        for (int i = 0; i < id.length(); i++) {
            if (!isHex(id.charAt(i))) return false;
        }
        return true;
    }

    static boolean isHex(int c) {
        return c >= '0' && c <= '9' || c >= 'a' && c <= 'f';
    }

    static String hash(String type, byte[] bytes, int off, int len) {
        if (!"blob".equals(type) && !"tree".equals(type) && !"commit".equals(type)) {
            throw new VcsException("unknown object type " + type);
        }
        byte[] prefix = (type + " " + len + "\n").getBytes(StandardCharsets.US_ASCII);
        return Sha256.hex(prefix, bytes, off, len);  // type, length and content are hashed
    }

    private static boolean verify(String id, StoredObject object) {
        if (!object.verified) {  // hash again and compare with the ID
            object.verified = id.equals(hash(object.type, object.buf, object.off, object.len));
        }
        return object.verified;
    }

    private static VcsException damaged(int position) {
        return new VcsException("object store is damaged at byte " + position);
    }
}

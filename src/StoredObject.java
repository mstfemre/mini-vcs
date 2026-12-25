// A slice of the loaded object file or the bytes of a pending object.
public final class StoredObject {
    public final String type;
    public final byte[] buf;
    public final int off;
    public final int len;
    public boolean verified;

    StoredObject(String type, byte[] buf, int off, int len, boolean verified) {
        this.type = type;
        this.buf = buf;
        this.off = off;
        this.len = len;
        this.verified = verified;
    }
}

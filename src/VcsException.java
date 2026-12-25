// An error whose message can be shown to the user.
public class VcsException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public VcsException(String message) {
        super(message);
    }
}

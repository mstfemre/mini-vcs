import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

// Starts a command in the process's working directory.
public final class Main {
    public static void main(String[] args) {
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        CommandLine cli = new CommandLine(Path.of(""), System.out, System.err);
        int code = 1;
        try {
            code = cli.execute(args, input);
        } catch (OutOfMemoryError | StackOverflowError e) {
            System.err.println("error: the data is too large for the available memory");
        }
        System.exit(code);
    }
}

import java.nio.charset.StandardCharsets;

// Converts between UTF-8 bytes and lines that retain their newline.
public class Lines {
    public static String[] split(byte[] data, int off, int len) {
        if (off < 0 || len < 0 || off > data.length - len) {
            throw new VcsException("Invalid line data range");
        }
        if (len == 0) {
            return new String[0];
        }
        int end = off + len;
        int count = 0;
        for (int index = off; index < end; index++) {
            if (data[index] == '\n') {
                count++;
            }
        }
        if (data[end - 1] != '\n') {
            count++;
        }

        String[] lines = new String[count];
        int line = 0;
        int start = off;
        for (int index = off; index < end; index++) {
            if (data[index] == '\n') {
                lines[line++] = new String(data, start, index - start + 1, StandardCharsets.UTF_8);
                start = index + 1;
            }
        }
        if (start < end) {
            lines[line] = new String(data, start, end - start, StandardCharsets.UTF_8);
        }
        return lines;
    }

    public static byte[] join(String[] lines) {
        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            text.append(line);
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }
}

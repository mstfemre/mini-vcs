import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

// Encodes whitespace and backslashes in state and object fields.
public class Text {
    static String decode(byte[] bytes, int off, int len, String error) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, off, len)).toString();
        } catch (CharacterCodingException e) {
            throw new VcsException(error);
        }
    }

    public static String escape(String value) {
        if (value.isEmpty()) return "\\e";
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\': result.append("\\\\"); break;
                case ' ': result.append("\\s"); break;
                case '\t': result.append("\\t"); break;
                case '\n': result.append("\\n"); break;
                case '\r': result.append("\\r"); break;
                default:
                    if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                        String hex = Integer.toHexString(c);
                        result.append("\\u").append("0000", 0, 4 - hex.length()).append(hex);
                    } else {
                        result.append(c);
                    }
            }
        }
        return result.toString();
    }

    public static String unescape(String value) {
        if (value.equals("\\e")) return "";
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\\') { result.append(c); continue; }
            if (++i == value.length()) throw new VcsException("Invalid escaped text");
            switch (value.charAt(i)) {
                case '\\': result.append('\\'); break;
                case 's': result.append(' '); break;
                case 't': result.append('\t'); break;
                case 'n': result.append('\n'); break;
                case 'r': result.append('\r'); break;
                case 'u':
                    if (value.length() - i < 5) throw new VcsException("Invalid escaped text");
                    int code = 0;
                    for (int end = i + 4; i < end; ) {
                        int digit = Character.digit(value.charAt(++i), 16);
                        if (digit < 0) throw new VcsException("Invalid escaped text");
                        code = code * 16 + digit;
                    }
                    result.append((char) code);
                    break;
                default: throw new VcsException("Invalid escaped text");
            }
        }
        return result.toString();
    }
}

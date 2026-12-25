// Splits shell and script lines into words, retaining quoted whitespace and empty arguments.
final class Tokenizer {
    static String[] split(String line) {
        DynamicArray<String> words = new DynamicArray<>();
        StringBuilder word = new StringBuilder();
        boolean quoted = false;
        boolean started = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (!quoted && !started && c == '#') break;
            if (!quoted && Character.isWhitespace(c)) {
                if (started) words.add(word.toString());
                word.setLength(0);
                started = false;
                continue;
            }
            started = true;
            if (c == '"') {
                quoted = !quoted;
            } else if (c == '\\' && i + 1 < line.length()
                    && (line.charAt(i + 1) == '"' || line.charAt(i + 1) == '\\')) {
                word.append(line.charAt(++i));
            } else {
                word.append(c);
            }
        }
        if (quoted) throw new VcsException("unclosed quote");
        if (started) words.add(word.toString());
        String[] result = new String[words.size()];
        for (int i = 0; i < result.length; i++) result[i] = words.get(i);
        return result;
    }
}

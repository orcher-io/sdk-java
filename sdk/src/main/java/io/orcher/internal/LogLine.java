package io.orcher.internal;

/** Keeps a log entry on one line, whatever its values hold. */
public final class LogLine {
    private LogLine() {}

    /** The text with its control characters and line separators written as escapes. */
    public static String of(String text) {
        int first = 0;
        while (first < text.length() && !breaks(text.charAt(first))) {
            first++;
        }
        if (first == text.length()) {
            return text;
        }
        var line = new StringBuilder(text.length() + 16).append(text, 0, first);
        for (int i = first; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\n' -> line.append("\\n");
                case '\r' -> line.append("\\r");
                case '\t' -> line.append("\\t");
                default -> {
                    if (breaks(c)) {
                        line.append("\\u%04X".formatted((int) c));
                    } else {
                        line.append(c);
                    }
                }
            }
        }
        return line.toString();
    }

    private static boolean breaks(char c) {
        return Character.isISOControl(c) || c == '\u2028' || c == '\u2029';
    }
}

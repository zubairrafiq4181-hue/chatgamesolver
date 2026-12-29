package com.chatgamesolver.solver;

import java.util.Arrays;

/**
 * Low-allocation string helpers for hot-path chat parsing.
 * Avoids regexes for formatting-code stripping and normalization.
 */
public final class TextUtils {
    private TextUtils() {}

    /**
     * Strips Minecraft section-sign (§) and ampersand (&) color/style codes
     * as well as hex codes (§x§r§r§g§g§b§b) in a single linear pass.
     */
    public static String stripFormatting(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        int len = input.length();
        boolean hasCode = false;
        for (int i = 0; i < len - 1; i++) {
            char c = input.charAt(i);
            if (c == '\u00A7' || c == '&') {
                if (isFormatCode(input.charAt(i + 1))) {
                    hasCode = true;
                    break;
                }
            }
        }
        if (!hasCode) {
            return input;
        }

        char[] out = new char[len];
        int o = 0;
        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if ((c == '\u00A7' || c == '&') && i + 1 < len) {
                char next = input.charAt(i + 1);
                if (next == 'x' || next == 'X') {
                    // Potential §x§r§r§g§g§b§b sequence
                    if (i + 13 < len && isHexColorSeq(input, i, c)) {
                        i += 13;
                        continue;
                    }
                }
                if (isFormatCode(next)) {
                    i++;
                    continue;
                }
            }
            out[o++] = c;
        }
        return new String(out, 0, o);
    }

    private static boolean isHexColorSeq(String s, int start, char prefix) {
        for (int k = 2; k <= 12; k += 2) {
            if (s.charAt(start + k) != prefix || !isHexDigit(s.charAt(start + k + 1))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isFormatCode(char c) {
        char lc = toLowerAscii(c);
        return (lc >= '0' && lc <= '9')
                || (lc >= 'a' && lc <= 'f')
                || (lc >= 'k' && lc <= 'o')
                || lc == 'r'
                || lc == 'x';
    }

    public static char toLowerAscii(char c) {
        return (c >= 'A' && c <= 'Z') ? (char) (c + 32) : c;
    }

    public static String toLowerAscii(String s) {
        int len = s.length();
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                char[] chars = s.toCharArray();
                for (int j = i; j < len; j++) {
                    chars[j] = toLowerAscii(chars[j]);
                }
                return new String(chars);
            }
        }
        return s;
    }

    /**
     * Canonical sorted-letter signature for O(1) anagram lookups.
     * Strips spaces, underscores, and hyphens; lowercases ASCII letters.
     */
    public static String anagramKey(String word) {
        int len = word.length();
        char[] buf = new char[len];
        int n = 0;
        for (int i = 0; i < len; i++) {
            char c = toLowerAscii(word.charAt(i));
            if (c == ' ' || c == '_' || c == '-' || c == '\t') {
                continue;
            }
            buf[n++] = c;
        }
        Arrays.sort(buf, 0, n);
        return new String(buf, 0, n);
    }

    /**
     * Reverses a string without allocating a StringBuilder.
     */
    public static String reverse(String s) {
        int len = s.length();
        char[] chars = new char[len];
        for (int i = 0; i < len; i++) {
            chars[i] = s.charAt(len - 1 - i);
        }
        return new String(chars);
    }

    /**
     * Normalizes a trivia question for O(1) HashMap lookup:
     * lowercased, punctuation stripped, whitespace collapsed and trimmed.
     */
    public static String normalizeQuestion(String q) {
        int len = q.length();
        char[] out = new char[len];
        int o = 0;
        boolean lastSpace = true;
        for (int i = 0; i < len; i++) {
            char c = toLowerAscii(q.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                out[o++] = c;
                lastSpace = false;
            } else if (!lastSpace) {
                out[o++] = ' ';
                lastSpace = true;
            }
        }
        if (o > 0 && out[o - 1] == ' ') {
            o--;
        }
        return new String(out, 0, o);
    }

    /**
     * Trims surrounding matching quotes or backticks and trailing sentence punctuation.
     */
    public static String stripQuotes(String s) {
        if (s == null) return "";
        int start = 0;
        int end = s.length();
        while (start < end && Character.isWhitespace(s.charAt(start))) start++;
        while (end > start && Character.isWhitespace(s.charAt(end - 1))) end--;
        if (end - start >= 2) {
            char first = s.charAt(start);
            char last = s.charAt(end - 1);
            if ((first == '"' && last == '"')
                    || (first == '\'' && last == '\'')
                    || (first == '`' && last == '`')
                    || (first == '\u201C' && last == '\u201D')
                    || (first == '\u2018' && last == '\u2019')) {
                start++;
                end--;
            }
        }
        return s.substring(start, end);
    }
}

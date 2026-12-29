package com.chatgamesolver.solver;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * High-speed dictionary with:
 * - O(1) anagram lookup via sorted-character keys
 * - Length-bucketed flat arrays for fast missing-letter pattern matching
 */
public final class WordDictionary {
    private static final int MAX_BUCKET_LENGTH = 64;

    private final Map<String, String> anagramIndex = new HashMap<>(4096);
    private final Map<String, String> exactLower = new HashMap<>(4096);
    private String[][] byLength = new String[0][];
    private int wordCount;

    public int size() {
        return wordCount;
    }

    public static WordDictionary load(Path extraWordsFile) {
        WordDictionary dict = new WordDictionary();
        Map<String, String> collected = new LinkedHashMap<>(4096);

        // 1. Bundled resource word list
        try (InputStream is = WordDictionary.class.getResourceAsStream("/assets/chatgamesolver/words.txt")) {
            if (is != null) {
                readStream(is, collected);
            }
        } catch (IOException ignored) {
        }

        // 2. User-provided extra word list (overrides/extends bundled list)
        if (extraWordsFile != null && Files.exists(extraWordsFile)) {
            try (InputStream is = Files.newInputStream(extraWordsFile)) {
                readStream(is, collected);
            } catch (IOException ignored) {
            }
        }

        dict.buildIndices(collected.values());
        return dict;
    }

    public static WordDictionary fromWords(Collection<String> words) {
        WordDictionary dict = new WordDictionary();
        Map<String, String> collected = new LinkedHashMap<>(words.size() * 2);
        for (String w : words) {
            addWord(w, collected);
        }
        dict.buildIndices(collected.values());
        return dict;
    }

    private static void readStream(InputStream is, Map<String, String> out) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                int comment = line.indexOf('#');
                if (comment >= 0) {
                    line = line.substring(0, comment);
                }
                addWord(line, out);
            }
        }
    }

    private static void addWord(String raw, Map<String, String> out) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return;
        String lower = TextUtils.toLowerAscii(trimmed);
        out.putIfAbsent(lower, trimmed);
    }

    @SuppressWarnings("unchecked")
    private void buildIndices(Collection<String> words) {
        List<String>[] buckets = new List[MAX_BUCKET_LENGTH + 1];
        int maxLen = 0;

        for (String word : words) {
            String lower = TextUtils.toLowerAscii(word);
            exactLower.putIfAbsent(lower, word);

            String key = TextUtils.anagramKey(word);
            if (!key.isEmpty()) {
                anagramIndex.putIfAbsent(key, word);
            }

            int len = word.length();
            if (len > 0 && len <= MAX_BUCKET_LENGTH) {
                if (buckets[len] == null) {
                    buckets[len] = new ArrayList<>();
                }
                buckets[len].add(lower);
                if (len > maxLen) {
                    maxLen = len;
                }
            }
            wordCount++;
        }

        byLength = new String[maxLen + 1][];
        for (int i = 1; i <= maxLen; i++) {
            if (buckets[i] != null) {
                byLength[i] = buckets[i].toArray(new String[0]);
            }
        }
    }

    /**
     * O(1) unscramble lookup. Returns original-cased word or null if not in dictionary.
     */
    public String unscramble(String scrambled) {
        if (scrambled == null || scrambled.isEmpty()) return null;
        String key = TextUtils.anagramKey(scrambled);
        if (key.isEmpty()) return null;
        return anagramIndex.get(key);
    }

    /**
     * Fast missing-letter match against length-bucketed word list.
     * Wildcards supported: '_', '*', '?'.
     */
    public String matchPattern(String rawPattern) {
        if (rawPattern == null || rawPattern.isEmpty()) return null;
        String pattern = TextUtils.toLowerAscii(rawPattern.trim());
        int len = pattern.length();
        if (len >= byLength.length || byLength[len] == null) {
            return null;
        }

        boolean hasWildcard = false;
        boolean hasLiteral = false;
        for (int i = 0; i < len; i++) {
            char c = pattern.charAt(i);
            if (c == '_' || c == '*' || c == '?') {
                hasWildcard = true;
            } else {
                hasLiteral = true;
            }
        }
        if (!hasWildcard || !hasLiteral) {
            return null;
        }

        String[] candidates = byLength[len];
        for (String candidate : candidates) {
            if (matches(pattern, candidate, len)) {
                return exactLower.getOrDefault(candidate, candidate);
            }
        }
        return null;
    }

    private static boolean matches(String pattern, String candidate, int len) {
        for (int i = 0; i < len; i++) {
            char p = pattern.charAt(i);
            if (p != '_' && p != '*' && p != '?' && p != candidate.charAt(i)) {
                return false;
            }
        }
        return true;
    }
}

package com.chatgamesolver.solver;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * O(1) normalized trivia Q&A store loaded from bundled defaults and optional user JSON.
 */
public final class TriviaStore {
    private static final Gson GSON = new Gson();
    private static final Type MAP_TYPE = new TypeToken<Map<String, String>>() {}.getType();

    private final Map<String, String> exactMap = new HashMap<>(512);
    private Entry[] entries = new Entry[0];

    public record Entry(String normalizedQuestion, String answer) {}

    public int size() {
        return exactMap.size();
    }

    public static TriviaStore load(Path extraTriviaFile) {
        TriviaStore store = new TriviaStore();
        Map<String, String> combined = new HashMap<>(512);

        try (InputStream is = TriviaStore.class.getResourceAsStream("/assets/chatgamesolver/trivia.json")) {
            if (is != null) {
                try (Reader reader = new InputStreamReader(is, StandardCharsets.UTF_8)) {
                    Map<String, String> bundled = GSON.fromJson(reader, MAP_TYPE);
                    if (bundled != null) {
                        for (Map.Entry<String, String> e : bundled.entrySet()) {
                            putNormalized(combined, e.getKey(), e.getValue());
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        if (extraTriviaFile != null && Files.exists(extraTriviaFile)) {
            try (Reader reader = Files.newBufferedReader(extraTriviaFile, StandardCharsets.UTF_8)) {
                Map<String, String> custom = GSON.fromJson(reader, MAP_TYPE);
                if (custom != null) {
                    for (Map.Entry<String, String> e : custom.entrySet()) {
                        putNormalized(combined, e.getKey(), e.getValue());
                    }
                }
            } catch (Exception ignored) {
            }
        }

        store.exactMap.putAll(combined);
        store.entries = combined.entrySet().stream()
                .map(e -> new Entry(e.getKey(), e.getValue()))
                .toArray(Entry[]::new);
        return store;
    }

    public static TriviaStore fromMap(Map<String, String> map) {
        TriviaStore store = new TriviaStore();
        for (Map.Entry<String, String> e : map.entrySet()) {
            putNormalized(store.exactMap, e.getKey(), e.getValue());
        }
        store.entries = store.exactMap.entrySet().stream()
                .map(e -> new Entry(e.getKey(), e.getValue()))
                .toArray(Entry[]::new);
        return store;
    }

    private static void putNormalized(Map<String, String> target, String question, String answer) {
        if (question == null || answer == null) return;
        String normQ = TextUtils.normalizeQuestion(question);
        String cleanA = answer.trim();
        if (!normQ.isEmpty() && !cleanA.isEmpty()) {
            target.put(normQ, cleanA);
        }
    }

    /**
     * Exact O(1) lookup first; falls back to fast substring scan on normalized message.
     */
    public String lookup(String rawMessage) {
        if (exactMap.isEmpty() || rawMessage == null || rawMessage.isEmpty()) {
            return null;
        }
        String norm = TextUtils.normalizeQuestion(rawMessage);
        if (norm.isEmpty()) {
            return null;
        }
        String exact = exactMap.get(norm);
        if (exact != null) {
            return exact;
        }
        // Only scan entries if message is reasonably long (avoids false positives on tiny words)
        if (norm.length() >= 8) {
            for (Entry entry : entries) {
                if (norm.contains(entry.normalizedQuestion())) {
                    return entry.answer();
                }
            }
        }
        return null;
    }
}

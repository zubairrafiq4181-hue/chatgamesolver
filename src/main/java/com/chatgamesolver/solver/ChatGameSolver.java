package com.chatgamesolver.solver;

import com.chatgamesolver.config.SolverConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Low-latency chat game solver engineered for sub-0.20 ms (200 µs) local compute time.
 *
 * Design choices:
 * - Single-pass formatting-code stripper (no regex)
 * - Fast lowercase substring pre-filters so regular chat bails out in < 1 µs
 * - Pre-compiled regexes for prompt extraction only after keyword hit
 * - O(1) sorted-letter anagram lookup and O(1) normalized trivia lookup
 * - Hand-written recursive-descent math parser (no ScriptEngine)
 * - JIT warm-up helper called during client initialization
 */
public final class ChatGameSolver {
    // --- Prompt extraction patterns (compiled once) ---

    private static final Pattern UNSCRAMBLE_QUOTED = Pattern.compile(
            "(?:unscramble|descramble|un-scramble)\\b[^\"'`]{0,40}[\"'`]([^\"'`]{2,48})[\"'`]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern UNSCRAMBLE_PLAIN = Pattern.compile(
            "(?:unscramble|descramble|un-scramble)(?:\\s+(?:the\\s+)?(?:word|phrase|item|block|mob))?\\s*[:\\->]?\\s+([A-Za-z][A-Za-z_\\-]{1,40})\\b",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern REVERSE_QUOTED = Pattern.compile(
            "(?:reverse|backwards?|unreverse)\\b[^\"'`]{0,40}[\"'`]([^\"'`]{2,64})[\"'`]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REVERSE_BACKWARDS_BEFORE = Pattern.compile(
            "(?:type|write|spell|say)\\s+[\"'`]?([A-Za-z0-9_\\-]{2,48})[\"'`]?\\s+backwards?\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REVERSE_PLAIN = Pattern.compile(
            "(?:reverse|unreverse)(?:\\s+(?:the\\s+)?(?:word|text|string))?\\s*[:\\->]?\\s+([A-Za-z0-9_\\-]{2,48})\\b",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern REACTION_QUOTED = Pattern.compile(
            "(?:type|write|say|repeat|copy)\\b[^\"'`]{0,40}[\"'`]([^\"'`]{1,64})[\"'`]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REACTION_PLAIN = Pattern.compile(
            "(?:first\\s+(?:player\\s+|one\\s+)?to\\s+(?:type|write|say)|(?:type|write)\\s+the\\s+(?:word|code|text)|fast\\s*type)\\s*[:\\->]??\\s+([A-Za-z0-9_\\-!@#$%^&*]{2,48})(?:\\s|$|\\.|!)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern MATH_EXPR = Pattern.compile(
            "(?:solve|calculate|compute|evaluate|math|what\\s+is|equals?|answer)\\b[^0-9\\-\\(+]{0,30}([\\(\\[\\s\\-+\\d][0-9.,\\s+\\-*/\u00D7\u00F7\u2212\u22C5xX^%\\(\\)\\[\\]]{1,48}[\\d\\)\\]])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BARE_MATH = Pattern.compile(
            "(-?\\d[\\d.,]*\\s*[+\\-*/\u00D7\u00F7\u2212^%]\\s*-?\\d[\\d.,]*(?:\\s*[+\\-*/\u00D7\u00F7\u2212^%]\\s*-?\\d[\\d.,]*)*)");

    private static final Pattern MISSING_LETTERS_PATTERN = Pattern.compile(
            "([A-Za-z_*?]{3,40})");

    private final WordDictionary dictionary;
    private final TriviaStore triviaStore;
    private final List<CompiledCustomRule> customRules;

    private record CompiledCustomRule(GameType type, Pattern pattern) {}

    public ChatGameSolver(WordDictionary dictionary, TriviaStore triviaStore, List<SolverConfig.CustomRule> rules) {
        this.dictionary = dictionary;
        this.triviaStore = triviaStore;
        this.customRules = new ArrayList<>();
        if (rules != null) {
            for (SolverConfig.CustomRule r : rules) {
                if (r != null && r.pattern != null && !r.pattern.isBlank() && r.type != null) {
                    try {
                        this.customRules.add(new CompiledCustomRule(r.type, Pattern.compile(r.pattern, Pattern.CASE_INSENSITIVE)));
                    } catch (RuntimeException ignored) {
                        // Ignore malformed user regex so valid rules keep working
                    }
                }
            }
        }
    }

    /**
     * Runs sample prompts through every solver branch so HotSpot JIT compiles
     * hot paths before the first live chat game arrives.
     */
    public void warmUp() {
        String[] samples = {
                "[ChatGames] Unscramble 'onmadid' to win!",
                "[ChatGames] Reverse 'ekac' first!",
                "[ChatGames] First to type 'XyZ987' wins!",
                "[ChatGames] Solve: (12 + 8) * 3 - 5",
                "[ChatGames] Fill in the blank: d_a_o_d",
                "[ChatGames] What is the default max stack size for ender pearls?",
                "Player123: hey anyone want to trade?"
        };
        for (int i = 0; i < 200; i++) {
            for (String s : samples) {
                solve(s);
            }
        }
    }

    /**
     * Solves a chat message if it matches a supported game format.
     * Returns null for regular chat messages.
     */
    public SolveResult solve(String rawMessage) {
        if (rawMessage == null || rawMessage.isEmpty()) {
            return null;
        }
        long startNanos = System.nanoTime();
        String clean = TextUtils.stripFormatting(rawMessage).trim();
        if (clean.length() < 4) {
            return null;
        }
        String lower = TextUtils.toLowerAscii(clean);

        // 1. User-defined custom rules run first (highest priority)
        if (!customRules.isEmpty()) {
            SolveResult custom = tryCustomRules(clean, startNanos);
            if (custom != null) return custom;
        }

        // 2. Unscramble
        if (lower.contains("unscrambl") || lower.contains("descrambl") || lower.contains("scrambl")) {
            String ans = tryUnscramble(clean);
            if (ans != null) {
                return new SolveResult(GameType.UNSCRAMBLE, ans, System.nanoTime() - startNanos);
            }
        }

        // 3. Reverse
        if (lower.contains("revers") || lower.contains("backward")) {
            String ans = tryReverse(clean);
            if (ans != null) {
                return new SolveResult(GameType.REVERSE, ans, System.nanoTime() - startNanos);
            }
        }

        // 4. Math (fast digit check before regex)
        if (hasDigit(clean) && (lower.contains("solve") || lower.contains("calculat")
                || lower.contains("comput") || lower.contains("evaluat")
                || lower.contains("math") || lower.contains("what is")
                || lower.contains("equal") || containsMathOperator(clean))) {
            String ans = tryMath(clean);
            if (ans != null) {
                return new SolveResult(GameType.MATH, ans, System.nanoTime() - startNanos);
            }
        }

        // 5. Missing letters / Fill-in-the-blank
        if ((clean.indexOf('_') >= 0 || clean.indexOf('*') >= 0 || hasInlineQuestionWildcard(clean))
                && (lower.contains("fill") || lower.contains("blank") || lower.contains("missing")
                || lower.contains("guess") || lower.contains("complete") || lower.contains("word"))) {
            String ans = tryMissingLetters(clean);
            if (ans != null) {
                return new SolveResult(GameType.MISSING_LETTERS, ans, System.nanoTime() - startNanos);
            }
        }

        // 6. Reaction / Type-this-word
        if (lower.contains("type") || lower.contains("write") || lower.contains("repeat")
                || lower.contains("copy") || lower.contains("say ") || lower.contains("fasttype")) {
            String ans = tryReaction(clean);
            if (ans != null) {
                return new SolveResult(GameType.REACTION, ans, System.nanoTime() - startNanos);
            }
        }

        // 7. Trivia
        if (lower.indexOf('?') >= 0 || lower.contains("trivia") || lower.contains("question")
                || lower.contains("quiz")) {
            String ans = triviaStore.lookup(clean);
            if (ans != null) {
                return new SolveResult(GameType.TRIVIA, ans, System.nanoTime() - startNanos);
            }
        }

        return null;
    }

    private SolveResult tryCustomRules(String clean, long startNanos) {
        for (CompiledCustomRule rule : customRules) {
            Matcher m = rule.pattern().matcher(clean);
            if (m.find() && m.groupCount() >= 1) {
                String payload = m.group(1);
                if (payload == null || payload.isBlank()) continue;
                String answer = switch (rule.type()) {
                    case REACTION, CUSTOM -> TextUtils.stripQuotes(payload);
                    case REVERSE -> TextUtils.reverse(TextUtils.stripQuotes(payload));
                    case UNSCRAMBLE -> dictionary.unscramble(TextUtils.stripQuotes(payload));
                    case MATH -> FastMathEvaluator.evaluate(payload);
                    case MISSING_LETTERS -> dictionary.matchPattern(TextUtils.stripQuotes(payload));
                    case TRIVIA -> triviaStore.lookup(payload);
                };
                if (answer != null && !answer.isEmpty()) {
                    return new SolveResult(rule.type(), answer, System.nanoTime() - startNanos);
                }
            }
        }
        return null;
    }

    private String tryUnscramble(String clean) {
        Matcher m = UNSCRAMBLE_QUOTED.matcher(clean);
        if (m.find()) {
            String ans = dictionary.unscramble(m.group(1));
            if (ans != null) return ans;
        }
        m = UNSCRAMBLE_PLAIN.matcher(clean);
        while (m.find()) {
            String token = m.group(1);
            if (isStopWord(token)) continue;
            String ans = dictionary.unscramble(token);
            if (ans != null) return ans;
        }
        // Fallback: try colon-separated tail (e.g. "Unscramble: onmadid")
        int colon = clean.lastIndexOf(':');
        if (colon >= 0 && colon + 1 < clean.length()) {
            String tail = TextUtils.stripQuotes(clean.substring(colon + 1));
            // Strip trailing punctuation like ! or .
            tail = stripTrailingPunct(tail);
            if (!tail.isEmpty() && tail.length() <= 40) {
                return dictionary.unscramble(tail);
            }
        }
        return null;
    }

    private String tryReverse(String clean) {
        Matcher m = REVERSE_QUOTED.matcher(clean);
        if (m.find()) {
            String payload = m.group(1).trim();
            if (!payload.isEmpty()) return TextUtils.reverse(payload);
        }
        m = REVERSE_BACKWARDS_BEFORE.matcher(clean);
        if (m.find()) {
            String payload = m.group(1).trim();
            if (!payload.isEmpty() && !isStopWord(payload)) return TextUtils.reverse(payload);
        }
        m = REVERSE_PLAIN.matcher(clean);
        while (m.find()) {
            String payload = m.group(1).trim();
            if (!isStopWord(payload)) return TextUtils.reverse(payload);
        }
        return null;
    }

    private String tryMath(String clean) {
        Matcher m = MATH_EXPR.matcher(clean);
        if (m.find()) {
            String candidate = m.group(1).trim();
            String ans = FastMathEvaluator.evaluate(candidate);
            if (ans != null) return ans;
        }
        m = BARE_MATH.matcher(clean);
        while (m.find()) {
            String candidate = m.group(1).trim();
            // Avoid accidentally matching plain dates like 2026-12-29 unless prompted as math
            if (isLikelyDate(candidate) && !clean.toLowerCase().contains("solve")
                    && !clean.toLowerCase().contains("what is")
                    && !clean.toLowerCase().contains("math")) {
                continue;
            }
            String ans = FastMathEvaluator.evaluate(candidate);
            if (ans != null) return ans;
        }
        return null;
    }

    private String tryMissingLetters(String clean) {
        Matcher m = MISSING_LETTERS_PATTERN.matcher(clean);
        while (m.find()) {
            String token = m.group(1);
            if (containsWildcard(token)) {
                String ans = dictionary.matchPattern(token);
                if (ans != null) return ans;
            }
        }
        return null;
    }

    private String tryReaction(String clean) {
        Matcher m = REACTION_QUOTED.matcher(clean);
        if (m.find()) {
            String payload = m.group(1).trim();
            if (!payload.isEmpty()) return payload;
        }
        m = REACTION_PLAIN.matcher(clean);
        if (m.find()) {
            String payload = stripTrailingPunct(m.group(1).trim());
            if (!payload.isEmpty() && !isStopWord(payload)) {
                return payload;
            }
        }
        return null;
    }

    private static boolean hasDigit(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') return true;
        }
        return false;
    }

    private static boolean containsMathOperator(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '+' || c == '*' || c == '/' || c == '\u00D7' || c == '\u00F7' || c == '^' || c == '%') {
                return true;
            }
        }
        return false;
    }

    private static boolean hasInlineQuestionWildcard(String s) {
        int len = s.length();
        for (int i = 1; i < len - 1; i++) {
            if (s.charAt(i) == '?' && Character.isLetter(s.charAt(i - 1)) && Character.isLetter(s.charAt(i + 1))) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsWildcard(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '_' || c == '*' || c == '?') return true;
        }
        return false;
    }

    private static boolean isLikelyDate(String expr) {
        int dashes = 0;
        for (int i = 0; i < expr.length(); i++) {
            if (expr.charAt(i) == '-') dashes++;
        }
        return dashes == 2 && expr.length() >= 8 && expr.length() <= 10;
    }

    private static String stripTrailingPunct(String s) {
        int end = s.length();
        while (end > 0) {
            char c = s.charAt(end - 1);
            if (c == '!' || c == '.' || c == '?' || c == ',' || c == ';') {
                end--;
            } else {
                break;
            }
        }
        return s.substring(0, end);
    }

    private static boolean isStopWord(String s) {
        return switch (TextUtils.toLowerAscii(s)) {
            case "the", "this", "that", "word", "phrase", "text", "string", "first", "to", "win", "for", "and" -> true;
            default -> false;
        };
    }
}

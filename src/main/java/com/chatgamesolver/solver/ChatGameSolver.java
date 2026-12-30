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
 * - Fast non-prompt guard (ignores win/answer/reward/cooldown lines so it never fires falsely)
 * - Fast lowercase substring pre-filters so regular chat bails out in < 1 µs
 * - Delimiter-first multi-word extraction (supports e.g. "temleh dnomaid" -> "diamond helmet")
 * - Split-packet hint API (solveWithHint / detectHeaderOnlyGameType) for multi-line server games
 * - O(1) sorted-letter anagram lookup and O(1) normalized trivia lookup
 * - Hand-written recursive-descent math parser (no ScriptEngine)
 * - JIT warm-up helper called during client initialization
 */
public final class ChatGameSolver {
    // --- Prompt extraction patterns (compiled once) ---

    private static final Pattern UNSCRAMBLE_QUOTED = Pattern.compile(
            "(?:unscramble|descramble|un-scramble)\\b[^\"'`]{0,50}[\"'`]([^\"'`]{2,64})[\"'`]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern UNSCRAMBLE_PLAIN = Pattern.compile(
            "(?:unscramble|descramble|un-scramble)(?:\\s+(?:the\\s+)?(?:word|phrase|item|block|mob|text))?\\s*[:\\->▸»›|]?\\s+([A-Za-z][A-Za-z_\\-]{1,40})\\b",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern REVERSE_QUOTED = Pattern.compile(
            "(?:reverse|backwards?|unreverse)\\b[^\"'`]{0,50}[\"'`]([^\"'`]{2,64})[\"'`]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REVERSE_BACKWARDS_BEFORE = Pattern.compile(
            "(?:type|write|spell|say)\\s+[\"'`]?([A-Za-z0-9_\\-]{2,48})[\"'`]?\\s+backwards?\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REVERSE_PLAIN = Pattern.compile(
            "(?:reverse|unreverse)(?:\\s+(?:the\\s+)?(?:word|phrase|text|string|item))?\\s*[:\\->▸»›|]?\\s+([A-Za-z0-9_\\-]{2,48})\\b",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern REACTION_QUOTED = Pattern.compile(
            "(?:type|write|say|repeat|copy)\\b[^\"'`]{0,50}[\"'`]([^\"'`]{1,64})[\"'`]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern REACTION_PLAIN = Pattern.compile(
            "(?:first\\s+(?:player\\s+|one\\s+)?to\\s+(?:type|write|say)|(?:type|write)\\s+the\\s+(?:word|code|text|phrase)|fast\\s*type)\\s*[:\\->▸»›|]?\\s+([A-Za-z0-9_\\-!@#$%^&*]{2,48})(?:\\s|$|\\.|!)",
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
                "[ChatGames] Unreverse: temleh dnomaid",
                "[ChatGames] Reverse 'ekac' first!",
                "[ChatGames] First to type 'XyZ987' wins!",
                "[ChatGames] Solve: (12 + 8) * 3 - 5",
                "[ChatGames] Fill in the blank: d_a_o_d",
                "[ChatGames] What is the default max stack size for ender pearls?",
                "KaruTozZz won the Unreverse in 3.80s!",
                "Player123: hey anyone want to trade?"
        };
        for (int i = 0; i < 200; i++) {
            for (String s : samples) {
                solve(s);
            }
        }
    }

    /**
     * Returns true when a message is a win notice, answer reveal, reward notice,
     * cooldown warning, or our own mod output — never a playable prompt.
     */
    public static boolean isNonPromptMessage(String lower) {
        return lower.startsWith("[cgs]")
                || lower.contains("won the ")
                || lower.contains(" has won")
                || lower.contains("winner:")
                || lower.contains("winner is")
                || lower.contains("answer:")
                || lower.contains("the answer was")
                || lower.contains("correct answer")
                || lower.contains("you earned ")
                || lower.contains("you received ")
                || lower.contains("coins for ")
                || lower.contains("for unreversing")
                || lower.contains("for unscrambling")
                || lower.contains("no one ")
                || lower.contains("nobody ")
                || lower.contains("time's up")
                || lower.contains("times up")
                || lower.contains("game ended")
                || lower.contains("game over")
                || lower.contains("please wait")
                || lower.contains("slow down")
                || lower.contains("cooldown")
                || lower.contains("correctly answered")
                || lower.contains("guessed it")
                || lower.contains("solved it")
                || lower.contains("typed it")
                || lower.contains("remember to join")
                || lower.contains("discord");
    }

    /**
     * Detects whether a message is a chat-game header/prompt line whose actual word
     * or expression will appear in a hover tooltip or on the very next chat packet.
     */
    public GameType detectHeaderOnlyGameType(String rawMessage) {
        if (rawMessage == null || rawMessage.isEmpty()) return null;
        String clean = TextUtils.stripFormatting(rawMessage).trim();
        if (clean.length() < 4) return null;
        String lower = TextUtils.toLowerAscii(clean);
        if (isNonPromptMessage(lower)) return null;

        if (lower.contains("unrevers") || lower.contains("revers") || lower.contains("backward")) {
            return GameType.REVERSE;
        }
        if (lower.contains("unscrambl") || lower.contains("descrambl") || lower.contains("scrambl")) {
            return GameType.UNSCRAMBLE;
        }
        if (lower.contains("solve") || lower.contains("math") || lower.contains("equation")
                || lower.contains("calculat")) {
            return GameType.MATH;
        }
        if (lower.contains("fill in") || lower.contains("blank") || lower.contains("missing letter")) {
            return GameType.MISSING_LETTERS;
        }
        if (lower.contains("trivia") || lower.contains("question") || lower.contains("quiz")) {
            return GameType.TRIVIA;
        }
        if (lower.contains("first to type") || lower.contains("type the word")
                || lower.contains("fasttype") || lower.contains("reaction")
                || lower.contains("type this")) {
            return GameType.REACTION;
        }
        return null;
    }

    /**
     * Solves a raw payload string directly using a known GameType (used for hover
     * tooltips and split multi-packet chat games).
     */
    public SolveResult solveWithHint(String rawPayload, GameType hint) {
        if (rawPayload == null || rawPayload.isBlank() || hint == null) {
            return null;
        }
        long startNanos = System.nanoTime();
        String clean = stripLeadingDecorations(stripTrailingPunct(TextUtils.stripQuotes(TextUtils.stripFormatting(rawPayload).trim())));
        if (clean.isEmpty()) {
            return null;
        }
        String lower = TextUtils.toLowerAscii(clean);
        if (isNonPromptMessage(lower) || isMetaLine(lower)) {
            return null;
        }

        String answer = switch (hint) {
            case REVERSE -> {
                if (isStopWord(clean) || isDurationToken(clean)) yield null;
                yield TextUtils.reverse(clean);
            }
            case UNSCRAMBLE -> dictionary.unscramble(clean);
            case MATH -> FastMathEvaluator.evaluate(clean);
            case MISSING_LETTERS -> dictionary.matchPattern(clean);
            case REACTION, CUSTOM -> {
                if (isStopWord(clean) || isDurationToken(clean) || clean.length() > 64) yield null;
                yield clean;
            }
            case TRIVIA -> triviaStore.lookup(clean);
        };

        if (answer == null || answer.isEmpty()) {
            return null;
        }
        return new SolveResult(hint, answer, System.nanoTime() - startNanos);
    }

    /**
     * Solves a chat message if it matches a supported game format.
     * Returns null for regular chat messages and win/end announcements.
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

        // 0. Immediately reject win announcements, answer reveals, cooldowns, and self output
        if (isNonPromptMessage(lower)) {
            return null;
        }

        // 1. User-defined custom rules run first (highest priority)
        if (!customRules.isEmpty()) {
            SolveResult custom = tryCustomRules(clean, startNanos);
            if (custom != null) return custom;
        }

        // 2. Unscramble
        if (lower.contains("unscrambl") || lower.contains("descrambl") || lower.contains("scrambl")) {
            String ans = tryUnscramble(clean, lower);
            if (ans != null) {
                return new SolveResult(GameType.UNSCRAMBLE, ans, System.nanoTime() - startNanos);
            }
        }

        // 3. Reverse / Unreverse
        if (lower.contains("revers") || lower.contains("backward")) {
            String ans = tryReverse(clean, lower);
            if (ans != null) {
                return new SolveResult(GameType.REVERSE, ans, System.nanoTime() - startNanos);
            }
        }

        // 4. Math (fast digit check before regex)
        if (hasDigit(clean) && (lower.contains("solve") || lower.contains("calculat")
                || lower.contains("comput") || lower.contains("evaluat")
                || lower.contains("math") || lower.contains("what is")
                || lower.contains("equal") || containsMathOperator(clean))) {
            String ans = tryMath(clean, lower);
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
            String ans = tryReaction(clean, lower);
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

    private String tryUnscramble(String clean, String lower) {
        // 1. Quoted word/phrase
        Matcher m = UNSCRAMBLE_QUOTED.matcher(clean);
        if (m.find()) {
            String ans = dictionary.unscramble(m.group(1));
            if (ans != null) return ans;
        }
        // 2. Delimiter tail (supports multi-word phrases like "onmadid temleh")
        String tail = extractDelimiterTail(clean);
        if (tail != null) {
            String ans = dictionary.unscramble(tail);
            if (ans != null) return ans;
        }
        // 3. Subsequent lines if multi-line message
        if (clean.indexOf('\n') >= 0) {
            String lineTail = extractNextLinePayload(clean, "scrambl");
            if (lineTail != null) {
                String ans = dictionary.unscramble(lineTail);
                if (ans != null) return ans;
            }
        }
        // 4. Plain token fallback (skip stop words & durations)
        m = UNSCRAMBLE_PLAIN.matcher(clean);
        while (m.find()) {
            String token = m.group(1);
            if (isStopWord(token) || isDurationToken(token)) continue;
            String ans = dictionary.unscramble(token);
            if (ans != null) return ans;
        }
        return null;
    }

    private String tryReverse(String clean, String lower) {
        // 1. Quoted word/phrase
        Matcher m = REVERSE_QUOTED.matcher(clean);
        if (m.find()) {
            String payload = m.group(1).trim();
            if (!payload.isEmpty() && !isStopWord(payload) && !isDurationToken(payload)) {
                return TextUtils.reverse(payload);
            }
        }
        // 2. Delimiter tail (handles "Unreverse: temleh dnomaid" -> "diamond helmet")
        String tail = extractDelimiterTail(clean);
        if (tail != null && !isStopWord(tail) && !isDurationToken(tail) && !isPhraseMeta(tail)) {
            return TextUtils.reverse(tail);
        }
        // 3. Multi-line payload (e.g. "CHATGAMES\nUnreverse the word!\ntemleh dnomaid")
        if (clean.indexOf('\n') >= 0) {
            String lineTail = extractNextLinePayload(clean, "revers");
            if (lineTail != null && !isStopWord(lineTail) && !isDurationToken(lineTail) && !isPhraseMeta(lineTail)) {
                return TextUtils.reverse(lineTail);
            }
        }
        // 4. "type <word> backwards"
        m = REVERSE_BACKWARDS_BEFORE.matcher(clean);
        if (m.find()) {
            String payload = m.group(1).trim();
            if (!payload.isEmpty() && !isStopWord(payload) && !isDurationToken(payload)) {
                return TextUtils.reverse(payload);
            }
        }
        // 5. Plain token fallback — strict stopword filter prevents matching "in" in "Unreverse in chat"!
        m = REVERSE_PLAIN.matcher(clean);
        while (m.find()) {
            String payload = m.group(1).trim();
            if (isStopWord(payload) || isDurationToken(payload)) continue;
            return TextUtils.reverse(payload);
        }
        return null;
    }

    private String tryMath(String clean, String lower) {
        Matcher m = MATH_EXPR.matcher(clean);
        if (m.find()) {
            String candidate = m.group(1).trim();
            String ans = FastMathEvaluator.evaluate(candidate);
            if (ans != null) return ans;
        }
        m = BARE_MATH.matcher(clean);
        while (m.find()) {
            String candidate = m.group(1).trim();
            if (isLikelyDate(candidate) && !lower.contains("solve")
                    && !lower.contains("what is")
                    && !lower.contains("math")) {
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

    private String tryReaction(String clean, String lower) {
        // 1. Quoted payload
        Matcher m = REACTION_QUOTED.matcher(clean);
        if (m.find()) {
            String payload = m.group(1).trim();
            if (!payload.isEmpty()) return payload;
        }
        // 2. Delimiter tail
        String tail = extractDelimiterTail(clean);
        if (tail != null && !isStopWord(tail) && !isDurationToken(tail) && !isPhraseMeta(tail)) {
            return tail;
        }
        // 3. Plain token fallback
        m = REACTION_PLAIN.matcher(clean);
        if (m.find()) {
            String payload = stripTrailingPunct(m.group(1).trim());
            if (!payload.isEmpty() && !isStopWord(payload) && !isDurationToken(payload)) {
                return payload;
            }
        }
        return null;
    }

    /**
     * Extracts payload after the last delimiter (':', '▸', '»', '›', '->') if present,
     * preserving multi-word answers like "temleh dnomaid".
     */
    private static String extractDelimiterTail(String clean) {
        int best = -1;
        int skip = 1;
        for (int i = clean.length() - 1; i >= 0; i--) {
            char c = clean.charAt(i);
            if (c == ':' || c == '\u25B8' || c == '\u00BB' || c == '\u203A' || c == '\u2192') {
                best = i;
                skip = 1;
                break;
            }
            if (c == '>' && i > 0 && clean.charAt(i - 1) == '-') {
                best = i - 1;
                skip = 2;
                break;
            }
        }
        if (best < 0 || best + skip >= clean.length()) {
            return null;
        }
        String raw = clean.substring(best + skip).trim();
        // Cut off trailing "to win", "for ", "in 15s", "(hover)" clauses if attached
        raw = stripTrailingClause(raw);
        raw = stripTrailingPunct(TextUtils.stripQuotes(raw.trim()));
        if (raw.isEmpty() || raw.length() > 64) {
            return null;
        }
        return raw;
    }

    private static String extractNextLinePayload(String clean, String keyword) {
        String[] lines = clean.split("\\r?\\n");
        boolean seenKeyword = false;
        for (String line : lines) {
            String trimmed = stripLeadingDecorations(line.trim());
            if (trimmed.isEmpty()) continue;
            String lowerLine = TextUtils.toLowerAscii(trimmed);
            if (!seenKeyword) {
                if (lowerLine.contains(keyword)) {
                    seenKeyword = true;
                }
                continue;
            }
            String candidate = stripTrailingPunct(TextUtils.stripQuotes(stripTrailingClause(trimmed)));
            if (!candidate.isEmpty() && !isMetaLine(TextUtils.toLowerAscii(candidate))) {
                return candidate;
            }
        }
        return null;
    }

    private static String stripLeadingDecorations(String s) {
        int start = 0;
        int len = s.length();
        while (start < len) {
            char c = s.charAt(start);
            if (c <= ' ' || c == '\u258E' || c == '\u258D' || c == '\u258F' || c == '|'
                    || c == '\u25B8' || c == '\u00BB' || c == '\u203A' || c == '>' || c == '-') {
                start++;
            } else {
                break;
            }
        }
        return s.substring(start);
    }

    private static String stripTrailingClause(String s) {
        String lower = TextUtils.toLowerAscii(s);
        String[] markers = {" to win", " for a ", " for ", " wins", " (hover", " [hover"};
        int cut = s.length();
        for (String marker : markers) {
            int idx = lower.indexOf(marker);
            if (idx > 0 && idx < cut) {
                cut = idx;
            }
        }
        return s.substring(0, cut).trim();
    }

    private static boolean isMetaLine(String lower) {
        return lower.equals("chatgames")
                || lower.contains("first player")
                || lower.contains("first to ")
                || lower.contains("hover here")
                || lower.contains("hover over")
                || lower.contains("type it in chat")
                || lower.contains("to win")
                || lower.contains("reward:")
                || lower.contains("prize:")
                || lower.contains("time left")
                || lower.contains("you have ")
                || lower.contains("seconds to");
    }

    private static boolean isPhraseMeta(String raw) {
        String lower = TextUtils.toLowerAscii(raw);
        return lower.contains("hover")
                || lower.contains("click")
                || lower.contains("chatgames")
                || lower.contains("reward")
                || lower.contains("prize")
                || lower.contains("seconds")
                || lower.contains("first to")
                || lower.contains("type the")
                || lower.contains("in chat")
                || lower.startsWith("the word")
                || lower.startsWith("this word");
    }

    private static boolean isDurationToken(String s) {
        int len = s.length();
        if (len < 2 || len > 8) return false;
        int i = 0;
        while (i < len && Character.isDigit(s.charAt(i))) i++;
        if (i == 0 || i == len) return false;
        String suffix = TextUtils.toLowerAscii(s.substring(i));
        return suffix.equals("s") || suffix.equals("sec") || suffix.equals("secs")
                || suffix.equals("ms") || suffix.equals("m") || suffix.equals("min");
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
        return switch (TextUtils.toLowerAscii(s.trim())) {
            case "a", "an", "and", "any", "are", "as", "at", "be", "by", "can",
                 "chat", "chatgame", "chatgames", "coins", "fast", "first", "for",
                 "from", "game", "games", "get", "got", "guess", "has", "have",
                 "here", "hover", "how", "if", "in", "into", "is", "it", "its",
                 "me", "min", "ms", "my", "no", "not", "of", "on", "one", "or",
                 "out", "over", "phrase", "player", "prize", "quick", "reward",
                 "say", "sec", "second", "seconds", "see", "show", "so", "solve",
                 "string", "text", "that", "the", "this", "time", "to", "type",
                 "up", "was", "we", "what", "when", "where", "who", "will", "win",
                 "winner", "wins", "with", "won", "word", "words", "write", "you",
                 "your", "following", "below", "correctly", "backwards", "reverse",
                 "unreverse", "scramble", "unscramble" -> true;
            default -> false;
        };
    }
}

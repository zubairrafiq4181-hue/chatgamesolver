package com.chatgamesolver;

import com.chatgamesolver.config.SolverConfig;
import com.chatgamesolver.solver.ChatGameSolver;
import com.chatgamesolver.solver.FastMathEvaluator;
import com.chatgamesolver.solver.GameType;
import com.chatgamesolver.solver.SolveResult;
import com.chatgamesolver.solver.TextUtils;
import com.chatgamesolver.solver.TriviaStore;
import com.chatgamesolver.solver.WordDictionary;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class ChatGameSolverTest {
    private static ChatGameSolver solver;

    @BeforeAll
    static void setUp() {
        WordDictionary dict = WordDictionary.load(null);
        TriviaStore trivia = TriviaStore.load(null);
        List<SolverConfig.CustomRule> rules = List.of(
                new SolverConfig.CustomRule("CustomEmoji", GameType.REACTION, "\\[GAME\\]\\s*copy\\s*>>\\s*(\\S+)")
        );
        solver = new ChatGameSolver(dict, trivia, rules);
        solver.warmUp();
    }

    @Test
    void stripsColorAndHexCodes() {
        assertEquals("Unscramble 'onmadid'",
                TextUtils.stripFormatting("§a§lUnscramble §x§f§f§0§0§0§0'onmadid'"));
        assertEquals("Solve: 12 + 34",
                TextUtils.stripFormatting("&6Solve: &e12 + 34"));
    }

    @Test
    void solvesMathExpressions() {
        assertEquals("55", FastMathEvaluator.evaluate("(12 + 8) * 3 - 5"));
        assertEquals("2000", FastMathEvaluator.evaluate("1,250 + 750"));
        assertEquals("16", FastMathEvaluator.evaluate("2 ^ 4"));
        assertEquals("7", FastMathEvaluator.evaluate("21 ÷ 3"));
        assertEquals("12", FastMathEvaluator.evaluate("3 × 4"));
        assertEquals("2.5", FastMathEvaluator.evaluate("5 / 2"));
        assertNull(FastMathEvaluator.evaluate("42"));
    }

    @Test
    void solvesAllBuiltInGameTypes() {
        SolveResult unscramble = solver.solve("§6[ChatGames] §eUnscramble 'onmadid' first to win!");
        assertNotNull(unscramble);
        assertEquals(GameType.UNSCRAMBLE, unscramble.type());
        assertEquals("diamond", unscramble.answer());

        SolveResult unscrambleColon = solver.solve("[Game] Unscramble the word: preecer");
        assertNotNull(unscrambleColon);
        assertEquals("creeper", unscrambleColon.answer());

        SolveResult reverse = solver.solve("[ChatGames] Reverse 'ekac' to win!");
        assertNotNull(reverse);
        assertEquals(GameType.REVERSE, reverse.type());
        assertEquals("cake", reverse.answer());

        SolveResult backwards = solver.solve("First to type drowssap backwards wins!");
        assertNotNull(backwards);
        assertEquals("password", backwards.answer());

        SolveResult reaction = solver.solve("[ChatReaction] First to type 'FastKey_99' wins $500!");
        assertNotNull(reaction);
        assertEquals(GameType.REACTION, reaction.type());
        assertEquals("FastKey_99", reaction.answer());

        SolveResult math = solver.solve("[ChatGames] Solve: (15 + 5) * 4 - 10");
        assertNotNull(math);
        assertEquals(GameType.MATH, math.type());
        assertEquals("70", math.answer());

        SolveResult missing = solver.solve("[ChatGames] Fill in the missing letters: d_a_o_d");
        assertNotNull(missing);
        assertEquals(GameType.MISSING_LETTERS, missing.type());
        assertEquals("diamond", missing.answer());

        SolveResult trivia = solver.solve("[Trivia] What is the default max stack size for ender pearls?");
        assertNotNull(trivia);
        assertEquals(GameType.TRIVIA, trivia.type());
        assertEquals("16", trivia.answer());

        SolveResult custom = solver.solve("[GAME] copy >> TurboWin77");
        assertNotNull(custom);
        assertEquals(GameType.REACTION, custom.type());
        assertEquals("TurboWin77", custom.answer());
    }

    @Test
    void avoidsFalseMatchesFromScreenshotAndHandlesMultiWord() {
        // Must NEVER fire on win notices, reward notices, answer reveals, cooldown warnings, or self messages
        assertNull(solver.solve("KaruTozZz won the Unreverse in 3.80s!"));
        assertNull(solver.solve("CHATGAMES ▸ You earned 120 Coins for unreversing in 3.80s!"));
        assertNull(solver.solve("Answer: diamond helmet"));
        assertNull(solver.solve("CHAT → Please wait 2.80s to send another message!"));
        assertNull(solver.solve("[CGS] Sent [Reverse]: ni in 0.049 ms (48.8 µs)"));

        // Must NEVER reverse stopword "in" when prompt says "Unreverse in chat:" or "Unreverse in 15s!"
        assertNull(solver.solve("CHATGAMES Unreverse in 15s!"));
        assertNull(solver.solve("First to unreverse in chat wins!"));

        // Multi-word Unreverse via delimiter
        SolveResult delim = solver.solve("CHATGAMES ▸ Unreverse: temleh dnomaid");
        assertNotNull(delim);
        assertEquals(GameType.REVERSE, delim.type());
        assertEquals("diamond helmet", delim.answer());

        // Multi-word Unreverse with "in chat:" prefix
        SolveResult inChat = solver.solve("First to unreverse in chat: temleh dnomaid");
        assertNotNull(inChat);
        assertEquals(GameType.REVERSE, inChat.type());
        assertEquals("diamond helmet", inChat.answer());

        // Multi-line Unreverse
        SolveResult multiLine = solver.solve("CHATGAMES\nUnreverse the word below!\ntemleh dnomaid");
        assertNotNull(multiLine);
        assertEquals(GameType.REVERSE, multiLine.type());
        assertEquals("diamond helmet", multiLine.answer());

        // Split-packet header hint + payload
        assertEquals(GameType.REVERSE, solver.detectHeaderOnlyGameType("Unreverse the word in chat!"));
        SolveResult hinted = solver.solveWithHint("temleh dnomaid", GameType.REVERSE);
        assertNotNull(hinted);
        assertEquals("diamond helmet", hinted.answer());

        // Multi-word Unscramble with newly added "diamond helmet"
        SolveResult unscr = solver.solve("Unscramble: dnmoiad htleme");
        assertNotNull(unscr);
        assertEquals("diamond helmet", unscr.answer());
    }

    @Test
    void ignoresNormalChatMessages() {
        assertNull(solver.solve("<Steve> hey does anyone have diamonds?"));
        assertNull(solver.solve("Server restart on 2026-12-29 at 18:00"));
        assertNull(solver.solve("Player joined the game"));
    }

    @Test
    void benchmarksSubPointTwoMillisecondLatency() {
        String[] prompts = {
                "§a[ChatGames] §eUnscramble 'onmadid' to win!",
                "§a[ChatGames] §eReverse 'ekac' first!",
                "§a[ChatGames] §eFirst to type 'XyZ987' wins!",
                "§a[ChatGames] §eSolve: (12 + 8) * 3 - 5",
                "§a[ChatGames] §eFill in the blank: d_a_o_d",
                "§a[ChatGames] §eWhat is the default max stack size for ender pearls?",
                "<Alex> anyone selling mending books?"
        };

        int iterations = 10_000;
        long[] allNanos = new long[iterations];
        int idx = 0;

        for (int i = 0; i < iterations; i++) {
            String msg = prompts[i % prompts.length];
            long t0 = System.nanoTime();
            solver.solve(msg);
            allNanos[idx++] = System.nanoTime() - t0;
        }

        Arrays.sort(allNanos);
        double avgUs = Arrays.stream(allNanos).average().orElse(0.0) / 1_000.0;
        double p50Us = allNanos[iterations / 2] / 1_000.0;
        double p95Us = allNanos[(int) (iterations * 0.95)] / 1_000.0;
        double p99Us = allNanos[(int) (iterations * 0.99)] / 1_000.0;

        System.out.printf(Locale.ROOT,
                "BENCHMARK (%d runs): avg=%.2f µs (%.4f ms), p50=%.2f µs, p95=%.2f µs, p99=%.2f µs%n",
                iterations, avgUs, avgUs / 1000.0, p50Us, p95Us, p99Us);

        // Ensure p99 local solve latency is strictly under 0.20 ms (200 µs)
        assertTrue(p99Us < 200.0, "Expected p99 solve time < 200 µs (0.20 ms), got " + p99Us + " µs");
    }
}

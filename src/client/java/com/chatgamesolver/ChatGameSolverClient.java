package com.chatgamesolver;

import com.chatgamesolver.config.SolverConfig;
import com.chatgamesolver.solver.ChatGameSolver;
import com.chatgamesolver.solver.GameType;
import com.chatgamesolver.solver.SolveResult;
import com.chatgamesolver.solver.TextUtils;
import com.chatgamesolver.solver.TriviaStore;
import com.chatgamesolver.solver.WordDictionary;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class ChatGameSolverClient implements ClientModInitializer {
    public static final String MOD_ID = "chatgamesolver";
    private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
    private static final long PENDING_WINDOW_MS = 2500L;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private static final ScheduledExecutorService DELAY_EXECUTOR =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ChatGameSolver-Delay");
                t.setDaemon(true);
                return t;
            });

    private Path configDir;
    private Path configFile;
    private Path extraWordsFile;
    private Path extraTriviaFile;
    private Path gameLogFile;

    private volatile SolverConfig config;
    private volatile ChatGameSolver solver;
    private volatile int dictionarySize;
    private volatile int triviaSize;

    private volatile String lastAnswer = "";
    private volatile long lastSentMillis = 0L;

    // Tracks header-only game messages (when servers split the prompt across 2 chat packets)
    private volatile GameType pendingGameType = null;
    private volatile long pendingExpiresAt = 0L;

    @Override
    public void onInitializeClient() {
        configDir = FabricLoader.getInstance().getConfigDir().resolve(MOD_ID);
        configFile = configDir.resolve("config.json");
        extraWordsFile = configDir.resolve("words.txt");
        extraTriviaFile = configDir.resolve("trivia.json");
        gameLogFile = configDir.resolve("last_games.log");

        reload();

        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) {
                handleIncomingMessage(message);
            }
        });

        ClientReceiveMessageEvents.CHAT.register((message, signedMessage, sender, params, receptionTimestamp) -> {
            SolverConfig cfg = config;
            if (cfg != null && cfg.listenChatMessages) {
                handleIncomingMessage(message);
            }
        });

        registerCommands();
        LOGGER.info("ChatGame Solver v1.0.1 initialized ({} words, {} trivia entries, JIT warmed).",
                dictionarySize, triviaSize);
    }

    private void reload() {
        SolverConfig loaded = SolverConfig.loadOrCreate(configFile);
        WordDictionary dict = WordDictionary.load(extraWordsFile);
        TriviaStore trivia = TriviaStore.load(extraTriviaFile);
        ChatGameSolver newSolver = new ChatGameSolver(dict, trivia, loaded.customRules);
        newSolver.warmUp();

        this.config = loaded;
        this.solver = newSolver;
        this.dictionarySize = dict.size();
        this.triviaSize = trivia.size();
        this.pendingGameType = null;
        this.pendingExpiresAt = 0L;
    }

    private void handleIncomingMessage(Component message) {
        SolverConfig cfg = config;
        ChatGameSolver activeSolver = solver;
        if (cfg == null || !cfg.enabled || activeSolver == null || message == null) {
            return;
        }

        String text = message.getString();
        String lower = TextUtils.toLowerAscii(TextUtils.stripFormatting(text).trim());

        // Never respond to our own messages, win/answer notices, rewards, or cooldown warnings
        if (ChatGameSolver.isNonPromptMessage(lower)) {
            if (lower.contains("won the ") || lower.contains("answer:") || lower.contains("no one ") || lower.contains("time's up")) {
                pendingGameType = null;
                pendingExpiresAt = 0L;
            }
            return;
        }

        String hoverText = extractFirstHoverText(message);
        GameType headerHint = activeSolver.detectHeaderOnlyGameType(text);
        SolveResult result = null;

        // 1. If the message explicitly says "hover" and has a hover tooltip, solve the hover payload first
        if (hoverText != null && !hoverText.isEmpty() && headerHint != null) {
            result = activeSolver.solveWithHint(hoverText, headerHint);
        }

        // 2. Normal single-message solve (handles quotes, delimiter tails, multi-line, math, trivia, etc.)
        if (result == null) {
            result = activeSolver.solve(text);
        }

        // 3. Fallback: try hover tooltip with full context if normal solve returned null
        if (result == null && hoverText != null && !hoverText.isEmpty()) {
            if (headerHint != null) {
                result = activeSolver.solveWithHint(hoverText, headerHint);
            }
            if (result == null) {
                result = activeSolver.solve(text + " \"" + hoverText + "\"");
            }
            if (result == null) {
                result = activeSolver.solve(hoverText);
            }
        }

        // 4. Split-packet fallback: previous packet announced the game type, this packet holds the payload
        long now = System.currentTimeMillis();
        if (result == null && pendingGameType != null && now <= pendingExpiresAt) {
            GameType hint = pendingGameType;
            result = activeSolver.solveWithHint(text, hint);
            if (result == null && hoverText != null && !hoverText.isEmpty()) {
                result = activeSolver.solveWithHint(hoverText, hint);
            }
            if (result != null) {
                pendingGameType = null;
                pendingExpiresAt = 0L;
            }
        }

        // 5. Remember header-only game messages for split-packet games
        if (result == null) {
            if (headerHint != null) {
                pendingGameType = headerHint;
                pendingExpiresAt = now + PENDING_WINDOW_MS;
            }
            if (headerHint != null || lower.contains("chatgames")) {
                logGameMessage("UNMATCHED", text, hoverText, null);
            }
            return;
        }

        pendingGameType = null;
        pendingExpiresAt = 0L;

        String answer = result.answer();
        if (answer.equalsIgnoreCase(lastAnswer) && (now - lastSentMillis) < cfg.cooldownMs) {
            return;
        }
        lastAnswer = answer;
        lastSentMillis = now;

        if (cfg.autoSend) {
            dispatchChat(answer, cfg.extraDelayMs);
        }

        logGameMessage("MATCHED", text, hoverText, result);

        if (cfg.debugTiming) {
            String timing = String.format(Locale.ROOT, "%.3f ms (%.1f µs)",
                    result.elapsedMillis(), result.elapsedMicros());
            String action = cfg.autoSend ? "Sent" : "Solved";
            notifyClient(Component.literal("[CGS] ")
                    .withStyle(ChatFormatting.AQUA)
                    .append(Component.literal(action + " [" + result.type().displayName() + "]: ")
                            .withStyle(ChatFormatting.GRAY))
                    .append(Component.literal(answer).withStyle(ChatFormatting.GREEN))
                    .append(Component.literal(" in " + timing).withStyle(ChatFormatting.DARK_GRAY)));
        }
    }

    private void logGameMessage(String status, String text, String hoverText, SolveResult result) {
        try {
            Files.createDirectories(configDir);
            StringBuilder line = new StringBuilder();
            line.append('[').append(LocalTime.now().format(TIME_FMT)).append("] ")
                    .append(status).append(" | text=").append(text.replace('\n', '⏎'));
            if (hoverText != null && !hoverText.isEmpty()) {
                line.append(" | hover=").append(hoverText.replace('\n', '⏎'));
            }
            if (result != null) {
                line.append(" | type=").append(result.type().name())
                        .append(" | answer=").append(result.answer())
                        .append(" | us=").append(String.format(Locale.ROOT, "%.1f", result.elapsedMicros()));
            }
            line.append('\n');
            Files.writeString(gameLogFile, line.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
        }
    }

    private void dispatchChat(String answer, long extraDelayMs) {
        if (extraDelayMs <= 0L) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                ClientPacketListener connection = mc.player.connection;
                if (connection != null) {
                    connection.sendChat(answer);
                }
            }
            return;
        }

        DELAY_EXECUTOR.schedule(() -> {
            Minecraft mc = Minecraft.getInstance();
            mc.execute(() -> {
                if (mc.player != null && mc.player.connection != null) {
                    mc.player.connection.sendChat(answer);
                }
            });
        }, extraDelayMs, TimeUnit.MILLISECONDS);
    }

    private static String extractFirstHoverText(Component root) {
        Style style = root.getStyle();
        if (style != null) {
            HoverEvent hover = style.getHoverEvent();
            if (hover instanceof HoverEvent.ShowText showText) {
                return showText.value().getString();
            }
        }
        for (Component sibling : root.getSiblings()) {
            String found = extractFirstHoverText(sibling);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static void notifyClient(Component msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(msg, false);
        }
    }

    private void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommandManager.literal("cgs")
                        .executes(ctx -> {
                            sendStatus();
                            return 1;
                        })
                        .then(ClientCommandManager.literal("toggle").executes(ctx -> {
                            config.enabled = !config.enabled;
                            config.save(configFile);
                            notifyClient(prefix().append(Component.literal(
                                    config.enabled ? "Enabled" : "Disabled")
                                    .withStyle(config.enabled ? ChatFormatting.GREEN : ChatFormatting.RED)));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("autosend").executes(ctx -> {
                            config.autoSend = !config.autoSend;
                            config.save(configFile);
                            notifyClient(prefix().append(Component.literal(
                                    "Auto-send: " + (config.autoSend ? "ON" : "OFF"))
                                    .withStyle(config.autoSend ? ChatFormatting.GREEN : ChatFormatting.YELLOW)));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("timing").executes(ctx -> {
                            config.debugTiming = !config.debugTiming;
                            config.save(configFile);
                            notifyClient(prefix().append(Component.literal(
                                    "Timing readout: " + (config.debugTiming ? "ON" : "OFF"))
                                    .withStyle(ChatFormatting.AQUA)));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("reload").executes(ctx -> {
                            reload();
                            notifyClient(prefix().append(Component.literal(
                                    "Reloaded (" + dictionarySize + " words, " + triviaSize + " trivia, "
                                            + config.customRules.size() + " custom rules)")
                                    .withStyle(ChatFormatting.GREEN)));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("status").executes(ctx -> {
                            sendStatus();
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("test")
                                .then(ClientCommandManager.argument("message", StringArgumentType.greedyString())
                                        .executes(ctx -> {
                                            String sample = StringArgumentType.getString(ctx, "message");
                                            SolveResult res = solver.solve(sample);
                                            if (res == null) {
                                                notifyClient(prefix().append(Component.literal("No match.")
                                                        .withStyle(ChatFormatting.RED)));
                                            } else {
                                                String timing = String.format(Locale.ROOT, "%.3f ms (%.1f µs)",
                                                        res.elapsedMillis(), res.elapsedMicros());
                                                notifyClient(prefix().append(Component.literal(
                                                        "[" + res.type().displayName() + "] " + res.answer()
                                                                + " in " + timing)
                                                        .withStyle(ChatFormatting.GREEN)));
                                            }
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("help").executes(ctx -> {
                            notifyClient(prefix().append(Component.literal(
                                    "Commands: toggle | autosend | timing | reload | status | test <msg>")
                                    .withStyle(ChatFormatting.GRAY)));
                            return 1;
                        }))
                ));
    }

    private void sendStatus() {
        notifyClient(prefix().append(Component.literal(String.format(
                "v1.0.1 Enabled=%s, AutoSend=%s, Delay=%dms, Cooldown=%dms, Words=%d, Trivia=%d, CustomRules=%d",
                config.enabled, config.autoSend, config.extraDelayMs, config.cooldownMs,
                dictionarySize, triviaSize, config.customRules.size()))
                .withStyle(ChatFormatting.GRAY)));
    }

    private static net.minecraft.network.chat.MutableComponent prefix() {
        return Component.literal("[CGS] ").withStyle(ChatFormatting.AQUA);
    }
}

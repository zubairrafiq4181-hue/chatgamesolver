package com.chatgamesolver.config;

import com.chatgamesolver.solver.GameType;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class SolverConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public boolean enabled = true;
    public boolean autoSend = true;
    public boolean listenChatMessages = false;
    public boolean debugTiming = true;
    public long cooldownMs = 1500L;
    public long extraDelayMs = 0L;
    public List<CustomRule> customRules = new ArrayList<>();

    public static final class CustomRule {
        public String name = "Example";
        public GameType type = GameType.REACTION;
        /** Regex with capture group 1 extracting the payload (word/expression/question). */
        public String pattern = "";

        public CustomRule() {}

        public CustomRule(String name, GameType type, String pattern) {
            this.name = name;
            this.type = type;
            this.pattern = pattern;
        }
    }

    public static SolverConfig loadOrCreate(Path path) {
        if (Files.exists(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                SolverConfig loaded = GSON.fromJson(reader, SolverConfig.class);
                if (loaded != null) {
                    if (loaded.customRules == null) {
                        loaded.customRules = new ArrayList<>();
                    }
                    if (loaded.cooldownMs < 0) loaded.cooldownMs = 0;
                    if (loaded.extraDelayMs < 0) loaded.extraDelayMs = 0;
                    return loaded;
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
        SolverConfig defaults = new SolverConfig();
        defaults.save(path);
        return defaults;
    }

    public void save(Path path) {
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                GSON.toJson(this, writer);
            }
        } catch (IOException ignored) {
        }
    }
}

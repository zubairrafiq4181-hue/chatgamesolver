package com.chatgamesolver.solver;

public record SolveResult(GameType type, String answer, long elapsedNanos) {
    public double elapsedMillis() {
        return elapsedNanos / 1_000_000.0;
    }

    public double elapsedMicros() {
        return elapsedNanos / 1_000.0;
    }
}

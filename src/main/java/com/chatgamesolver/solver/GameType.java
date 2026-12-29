package com.chatgamesolver.solver;

public enum GameType {
    REACTION("Reaction"),
    UNSCRAMBLE("Unscramble"),
    REVERSE("Reverse"),
    MATH("Math"),
    MISSING_LETTERS("Fill-in"),
    TRIVIA("Trivia"),
    CUSTOM("Custom");

    private final String displayName;

    GameType(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}

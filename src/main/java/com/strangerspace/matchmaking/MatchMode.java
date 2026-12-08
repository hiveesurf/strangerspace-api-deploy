package com.strangerspace.matchmaking;

public enum MatchMode {
    ONE_TO_ONE(2),
    GROUP_3(3),
    GROUP_4(4);

    private final int size;

    MatchMode(int size) {
        this.size = size;
    }

    public int size() {
        return size;
    }

    public static MatchMode from(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return MatchMode.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }
}

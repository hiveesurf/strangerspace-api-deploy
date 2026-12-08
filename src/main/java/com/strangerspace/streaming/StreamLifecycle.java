package com.strangerspace.streaming;

public final class StreamLifecycle {

    private StreamLifecycle() {
    }

    public static boolean allows(String from, String to) {
        if (from == null || to == null) {
            return false;
        }
        if (from.equals(to)) {
            return from.equals("STARTING") || from.equals("LIVE") || from.equals("RECONNECTING") || from.equals("ENDED") || from.equals("FAILED");
        }
        return switch (from) {
            case "CREATED" -> to.equals("STARTING") || to.equals("FAILED") || to.equals("ENDED");
            case "STARTING" -> to.equals("LIVE") || to.equals("FAILED") || to.equals("ENDING") || to.equals("ENDED");
            case "LIVE" -> to.equals("RECONNECTING") || to.equals("ENDING") || to.equals("ENDED") || to.equals("FAILED");
            case "RECONNECTING" -> to.equals("LIVE") || to.equals("ENDING") || to.equals("ENDED") || to.equals("FAILED");
            case "ENDING" -> to.equals("ENDED");
            default -> false;
        };
    }

    /**
     * Comment slow mode grows with the audience so one stream cannot flood every viewer's socket.
     */
    public static int slowModeSeconds(long viewers, int baseSeconds) {
        int base = Math.max(1, baseSeconds);
        if (viewers < 100) {
            return base;
        }
        if (viewers < 500) {
            return Math.max(base, 5);
        }
        return Math.max(base, 10);
    }
}

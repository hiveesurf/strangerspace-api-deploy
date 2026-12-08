package com.strangerspace.common;

import java.security.SecureRandom;
import java.util.HexFormat;

public final class Ids {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();

    private Ids() {
    }

    public static String guestId() {
        return "g_" + randomHex(16);
    }

    public static String roomId() {
        return "r_" + randomHex(16);
    }

    public static String streamId() {
        return "s_" + randomHex(16);
    }

    public static String voiceRoomId() {
        return "v_" + randomHex(16);
    }

    public static String bondId() {
        return "b_" + randomHex(16);
    }

    public static String connectionId() {
        return "c_" + randomHex(16);
    }

    public static String inviteId() {
        return "i_" + randomHex(16);
    }

    public static String bridgeId() {
        return "br_" + randomHex(16);
    }

    public static String userId() {
        return "u_" + randomHex(16);
    }

    public static String userSessionId() {
        return "us_" + randomHex(16);
    }

    public static String eventId() {
        return "e_" + randomHex(8);
    }

    public static String secret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String randomHex(int bytes) {
        byte[] buffer = new byte[bytes];
        RANDOM.nextBytes(buffer);
        return HexFormat.of().formatHex(buffer);
    }

    public static String displayToken() {
        return randomHex(3);
    }

    public static int nextInt(int bound) {
        return RANDOM.nextInt(bound);
    }

    public static String code(int length) {
        StringBuilder builder = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            builder.append(CROCKFORD[RANDOM.nextInt(CROCKFORD.length)]);
        }
        return builder.toString();
    }
}

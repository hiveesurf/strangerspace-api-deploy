package com.strangerspace.guest;

import com.strangerspace.common.Ids;

public final class DisplayNameGenerator {

    private static final String[] ADJECTIVES = {
            "Curious", "Quiet", "Blue", "Amber", "Silver", "Lucky", "Bright", "Gentle",
            "Rapid", "Cosmic", "Hidden", "Golden", "Misty", "Bold", "Calm", "Neon"
    };
    private static final String[] NOUNS = {
            "Panda", "Comet", "Fox", "Harbor", "Otter", "Sparrow", "Lantern", "River",
            "Maple", "Orbit", "Willow", "Falcon", "Quartz", "Meadow", "Nova", "Cedar"
    };

    private DisplayNameGenerator() {
    }

    public static String generate() {
        return ADJECTIVES[Ids.nextInt(ADJECTIVES.length)] + " " + NOUNS[Ids.nextInt(NOUNS.length)];
    }
}

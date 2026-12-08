package com.strangerspace.realtime;

import java.util.Map;

public record RealtimeEvent(String type, String version, Map<String, Object> data) {

    public static RealtimeEvent of(String type, Map<String, Object> data) {
        return new RealtimeEvent(type, "1", data);
    }
}

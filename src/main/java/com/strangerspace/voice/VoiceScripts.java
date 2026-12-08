package com.strangerspace.voice;

import org.springframework.data.redis.core.script.DefaultRedisScript;

final class VoiceScripts {

    /**
     * Prunes stale members, then admits the guest only if they already hold a seat or a seat is free.
     * KEYS[1] members zset. ARGV: guestId, nowMillis, cutoffMillis, maxParticipants, ttlSeconds.
     */
    static final DefaultRedisScript<Long> CLAIM_SEAT = new DefaultRedisScript<>("""
            redis.call('ZREMRANGEBYSCORE', KEYS[1], 0, ARGV[3])
            local already = redis.call('ZSCORE', KEYS[1], ARGV[1])
            if not already and redis.call('ZCARD', KEYS[1]) >= tonumber(ARGV[4]) then
              return 0
            end
            redis.call('ZADD', KEYS[1], ARGV[2], ARGV[1])
            redis.call('EXPIRE', KEYS[1], ARGV[5])
            return 1
            """, Long.class);

    private VoiceScripts() {
    }
}

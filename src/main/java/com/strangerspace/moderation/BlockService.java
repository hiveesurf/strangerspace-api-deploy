package com.strangerspace.moderation;

import com.strangerspace.common.RedisKeys;
import com.strangerspace.config.AppProperties;
import com.strangerspace.guest.GuestSignals;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class BlockService {

    private final StringRedisTemplate redis;
    private final AppProperties properties;
    private final GuestSignals signals;

    public BlockService(StringRedisTemplate redis, AppProperties properties, GuestSignals signals) {
        this.redis = redis;
        this.properties = properties;
        this.signals = signals;
    }

    public void block(String subjectRef, String targetRef) {
        redis.opsForValue().set(RedisKeys.block(subjectRef, targetRef), "1", properties.getModeration().getBlockTtl());
        redis.opsForValue().set(RedisKeys.block(targetRef, subjectRef), "1", properties.getModeration().getBlockTtl());
        signals.block(subjectRef, targetRef);
    }

    public boolean blocked(String subjectRef, String targetRef) {
        if (subjectRef == null || targetRef == null || subjectRef.equals(targetRef)) {
            return false;
        }
        return Boolean.TRUE.equals(redis.hasKey(RedisKeys.block(subjectRef, targetRef)))
                || Boolean.TRUE.equals(redis.hasKey(RedisKeys.block(targetRef, subjectRef)))
                || signals.blocked(subjectRef, targetRef);
    }
}

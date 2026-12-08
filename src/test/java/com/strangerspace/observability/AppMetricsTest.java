package com.strangerspace.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.strangerspace.common.RedisKeys;
import com.strangerspace.matchmaking.MatchMode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

class AppMetricsTest {

    private StringRedisTemplate redis;
    private HashOperations<String, Object, Object> hash;
    private AppMetrics metrics;
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-20T15:30:00Z"), ZoneOffset.UTC);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        hash = mock(HashOperations.class);
        ListOperations<String, String> list = mock(ListOperations.class);
        when(redis.opsForHash()).thenReturn(hash);
        when(redis.opsForList()).thenReturn(list);
        when(hash.increment(anyString(), any(), anyLong())).thenReturn(1L);
        when(hash.entries(anyString())).thenReturn(Map.of());
        metrics = new AppMetrics(new SimpleMeterRegistry(), redis, clock);
    }

    @Test
    void roomFormedWritesModeDayMonthAndLifetime() {
        metrics.roomFormed(MatchMode.GROUP_3, List.of(Duration.ofSeconds(4), Duration.ofSeconds(6)));

        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(hash, org.mockito.Mockito.atLeast(4)).increment(keys.capture(), eq("videoGroup3"), eq(1L));
        assertThat(keys.getAllValues()).contains(
                RedisKeys.metricsDay("2026-10-20"),
                RedisKeys.metricsMonth("2026-10"),
                RedisKeys.metricsLifetime()
        );
        verify(hash).increment(RedisKeys.metricsDay("2026-10-20"), "matches", 1L);
    }

    @Test
    void streamAndVoiceCapsAreBucketed() {
        metrics.streamCreated(10);
        metrics.streamWentLive();
        metrics.voiceRoomCreated(8);

        verify(hash).increment(RedisKeys.metricsDay("2026-10-20"), "streamCap10", 1L);
        verify(hash).increment(RedisKeys.metricsDay("2026-10-20"), "streamsLive", 1L);
        verify(hash).increment(RedisKeys.metricsDay("2026-10-20"), "voiceCap8", 1L);
    }

    @Test
    void dayTotalsReturnZeroFilledFields() {
        when(hash.entries(RedisKeys.metricsDay("2026-10-20"))).thenReturn(Map.of("videoOneToOne", "3", "voiceCreated", "2"));
        Map<String, Long> totals = metrics.dayTotals(LocalDate.of(2026, 10, 20));
        assertThat(totals.get("videoOneToOne")).isEqualTo(3L);
        assertThat(totals.get("voiceCreated")).isEqualTo(2L);
        assertThat(totals.get("videoGroup4")).isZero();
        assertThat(YearMonth.from(LocalDate.of(2026, 10, 20)).toString()).isEqualTo("2026-10");
    }
}

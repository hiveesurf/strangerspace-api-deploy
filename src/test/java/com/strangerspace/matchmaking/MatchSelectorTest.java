package com.strangerspace.matchmaking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MatchSelectorTest {

    private final Instant start = Instant.parse("2026-10-12T00:00:00Z");

    @Test
    void oneToOneRequiresTwoPeople() {
        QueuedGuest requester = guest("a", MatchMode.ONE_TO_ONE, "en", "music", start);
        assertTrue(MatchSelector.select(requester, List.of(requester), Duration.ofSeconds(20), start.plusSeconds(1), (x, y) -> false).isEmpty());
    }

    @Test
    void groupOfThreeDoesNotMatchTwo() {
        QueuedGuest requester = guest("a", MatchMode.GROUP_3, "", "", start);
        QueuedGuest other = guest("b", MatchMode.GROUP_3, "", "", start);
        assertTrue(MatchSelector.select(requester, List.of(requester, other), Duration.ofSeconds(20), start.plusSeconds(5), (x, y) -> false).isEmpty());
    }

    @Test
    void groupOfFourSelectsExactlyFour() {
        List<QueuedGuest> pool = List.of(
                guest("a", MatchMode.GROUP_4, "", "", start),
                guest("b", MatchMode.GROUP_4, "", "", start.plusSeconds(1)),
                guest("c", MatchMode.GROUP_4, "", "", start.plusSeconds(2)),
                guest("d", MatchMode.GROUP_4, "", "", start.plusSeconds(3)),
                guest("e", MatchMode.GROUP_4, "", "", start.plusSeconds(4))
        );
        List<QueuedGuest> selected = MatchSelector.select(pool.getFirst(), pool, Duration.ofSeconds(20), start.plusSeconds(5), (x, y) -> false);
        assertEquals(4, selected.size());
        assertEquals("a", selected.getFirst().guestId());
    }

    @Test
    void languageIsHardUntilRelaxationWindow() {
        QueuedGuest requester = guest("a", MatchMode.ONE_TO_ONE, "en", "", start);
        QueuedGuest other = guest("b", MatchMode.ONE_TO_ONE, "es", "", start);
        assertTrue(MatchSelector.select(requester, List.of(requester, other), Duration.ofSeconds(20), start.plusSeconds(10), (x, y) -> false).isEmpty());
        List<QueuedGuest> relaxed = MatchSelector.select(requester, List.of(requester, other), Duration.ofSeconds(20), start.plusSeconds(50), (x, y) -> false);
        assertEquals(2, relaxed.size());
    }

    @Test
    void blocksAreNeverRelaxed() {
        QueuedGuest requester = guest("a", MatchMode.ONE_TO_ONE, "", "", start);
        QueuedGuest other = guest("b", MatchMode.ONE_TO_ONE, "", "", start);
        Set<String> blocked = Set.of("sub-a|sub-b");
        assertTrue(MatchSelector.select(requester, List.of(requester, other), Duration.ofSeconds(20), start.plusSeconds(80),
                (left, right) -> blocked.contains(left + "|" + right) || blocked.contains(right + "|" + left)).isEmpty());
    }

    @Test
    void doesNotReserveTheSameGuestTwice() {
        QueuedGuest requester = guest("a", MatchMode.GROUP_3, "", "", start);
        QueuedGuest other = guest("b", MatchMode.GROUP_3, "", "", start);
        List<QueuedGuest> selected = MatchSelector.select(requester, List.of(requester, other, other), Duration.ofSeconds(20), start.plusSeconds(1), (x, y) -> false);
        assertTrue(selected.isEmpty() || selected.stream().map(QueuedGuest::guestId).distinct().count() == selected.size());
    }

    private QueuedGuest guest(String id, MatchMode mode, String language, String interest, Instant enqueued) {
        return new QueuedGuest(id, "sub-" + id, "Name " + id, mode, language, interest, enqueued);
    }
}

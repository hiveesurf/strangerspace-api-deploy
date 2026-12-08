package com.strangerspace.matchmaking;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * Soft language and interest matching. Blocks are never relaxed.
 * Phase 1, until relaxAfter: language and interest must match when set.
 * Phase 2, until 2x relaxAfter: language must match when set.
 * Phase 3: optional preferences are ignored.
 */
public final class MatchSelector {

    private MatchSelector() {
    }

    public static List<QueuedGuest> select(
            QueuedGuest requester,
            List<QueuedGuest> pool,
            Duration relaxAfter,
            Instant now,
            BiPredicate<String, String> blocked
    ) {
        int neededOthers = requester.mode().size() - 1;
        Duration waited = Duration.between(requester.enqueuedAt(), now);
        if (waited.isNegative()) {
            waited = Duration.ZERO;
        }
        List<QueuedGuest> compatible = new ArrayList<>();
        for (QueuedGuest candidate : pool) {
            if (candidate.guestId().equals(requester.guestId()) || candidate.mode() != requester.mode()) {
                continue;
            }
            if (!fitsPreferences(requester, candidate, waited, relaxAfter)) {
                continue;
            }
            if (blocked.test(requester.subjectRef(), candidate.subjectRef())) {
                continue;
            }
            compatible.add(candidate);
        }
        compatible.sort(Comparator
                .comparingInt((QueuedGuest candidate) -> preferenceScore(requester, candidate)).reversed()
                .thenComparing(QueuedGuest::enqueuedAt));
        if (compatible.size() < neededOthers) {
            return List.of();
        }
        List<QueuedGuest> chosen = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        chosen.add(requester);
        seen.add(requester.guestId());
        for (QueuedGuest candidate : compatible) {
            if (!seen.add(candidate.guestId()) || pairBlocked(chosen, candidate, blocked)) {
                continue;
            }
            chosen.add(candidate);
            if (chosen.size() == requester.mode().size()) {
                return List.copyOf(chosen);
            }
        }
        return List.of();
    }

    private static boolean pairBlocked(List<QueuedGuest> chosen, QueuedGuest candidate, BiPredicate<String, String> blocked) {
        for (QueuedGuest existing : chosen) {
            if (blocked.test(existing.subjectRef(), candidate.subjectRef())) {
                return true;
            }
        }
        return false;
    }

    static boolean fitsPreferences(QueuedGuest requester, QueuedGuest candidate, Duration waited, Duration relaxAfter) {
        boolean languageRequired = !requester.language().isBlank() && waited.compareTo(relaxAfter.multipliedBy(2)) < 0;
        boolean interestRequired = !requester.interest().isBlank() && waited.compareTo(relaxAfter) < 0;
        if (languageRequired && !requester.language().equalsIgnoreCase(candidate.language())) {
            return false;
        }
        if (interestRequired && !requester.interest().equalsIgnoreCase(candidate.interest())) {
            return false;
        }
        return true;
    }

    private static int preferenceScore(QueuedGuest requester, QueuedGuest candidate) {
        int score = 0;
        if (!requester.language().isBlank() && requester.language().equalsIgnoreCase(candidate.language())) {
            score += 2;
        }
        if (!requester.interest().isBlank() && requester.interest().equalsIgnoreCase(candidate.interest())) {
            score += 1;
        }
        return score;
    }
}

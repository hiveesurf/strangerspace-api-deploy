package com.strangerspace.games;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/** Native in-call icebreaker catalog. */
public final class GameCatalog {

    public record GameInfo(
            String id,
            String name,
            String provider,
            String players,
            String blurb,
            boolean locked
    ) {
    }

    private static final List<GameInfo> GAMES = List.of(
            new GameInfo("tictactoe", "Tic Tac Toe", "native", "2", "Classic Xs and Os beside the call.", false),
            new GameInfo("rps", "Rock Paper Scissors", "native", "2", "Best of a quick throw.", true),
            new GameInfo("dots", "Dots & Boxes", "native", "2", "Claim sides, close boxes.", true)
    );

    private static final Map<String, GameInfo> BY_ID = GAMES.stream()
            .collect(Collectors.toUnmodifiableMap(GameInfo::id, g -> g));

    private GameCatalog() {
    }

    public static List<GameInfo> all() {
        return GAMES;
    }

    public static Optional<GameInfo> find(String gameId) {
        if (gameId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_ID.get(gameId.trim().toLowerCase()));
    }
}

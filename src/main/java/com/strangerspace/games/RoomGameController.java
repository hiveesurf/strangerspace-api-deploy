package com.strangerspace.games;

import com.strangerspace.guest.GuestAuthenticationFilter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class RoomGameController {

    private final RoomGameService games;

    public RoomGameController(RoomGameService games) {
        this.games = games;
    }

    @GetMapping("/games/catalog")
    public List<GameCatalog.GameInfo> catalog() {
        return games.catalog();
    }

    @GetMapping("/rooms/{roomId}/games/current")
    public RoomGameService.RoomGameView current(@PathVariable String roomId) {
        return games.current(GuestAuthenticationFilter.current(), roomId);
    }

    @PostMapping("/rooms/{roomId}/games")
    public RoomGameService.RoomGameView start(@PathVariable String roomId, @Valid @RequestBody StartGameRequest request) {
        return games.start(GuestAuthenticationFilter.current(), roomId, request.gameId());
    }

    @PostMapping("/rooms/{roomId}/games/move")
    public RoomGameService.RoomGameView move(@PathVariable String roomId, @Valid @RequestBody MoveRequest request) {
        return games.move(GuestAuthenticationFilter.current(), roomId, request.cell());
    }

    @PostMapping("/rooms/{roomId}/games/rematch")
    public RoomGameService.RoomGameView rematch(@PathVariable String roomId) {
        return games.rematch(GuestAuthenticationFilter.current(), roomId);
    }

    @DeleteMapping("/rooms/{roomId}/games")
    public void stop(@PathVariable String roomId) {
        games.stop(GuestAuthenticationFilter.current(), roomId);
    }

    public record StartGameRequest(@NotBlank @Size(max = 40) String gameId) {
    }

    public record MoveRequest(@NotNull @Min(0) @Max(8) Integer cell) {
    }
}

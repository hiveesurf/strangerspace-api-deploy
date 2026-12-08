package com.strangerspace.rooms;

import com.strangerspace.connect.ConnectAgainService;
import com.strangerspace.guest.GuestAuthenticationFilter;
import com.strangerspace.guest.GuestSession;
import com.strangerspace.media.IssuedMediaToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/rooms")
public class RoomController {

    private final RoomService rooms;
    private final ConnectAgainService connectAgain;

    public RoomController(RoomService rooms, ConnectAgainService connectAgain) {
        this.rooms = rooms;
        this.connectAgain = connectAgain;
    }

    @GetMapping("/{roomId}/status")
    public RoomService.RoomStatusView status(@PathVariable String roomId) {
        return rooms.status(GuestAuthenticationFilter.current(), roomId);
    }

    @PostMapping("/{roomId}/join-token")
    public IssuedMediaToken joinToken(@PathVariable String roomId) {
        return rooms.joinToken(GuestAuthenticationFilter.current(), roomId);
    }

    @PostMapping("/{roomId}/leave")
    public void leave(@PathVariable String roomId) {
        GuestSession guest = GuestAuthenticationFilter.current();
        // Open the post-call Connect Again window while both members are still visible.
        connectAgain.preserveWindow(roomId);
        rooms.leave(guest, roomId);
    }
}

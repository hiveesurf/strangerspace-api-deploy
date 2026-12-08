package com.strangerspace.connect;

import com.strangerspace.guest.GuestAuthenticationFilter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BridgeRoomController {

    private final BridgeRoomService bridges;

    public BridgeRoomController(BridgeRoomService bridges) {
        this.bridges = bridges;
    }

    @GetMapping("/api/v1/bridges/{bridgeId}")
    public BridgeRoomService.BridgeView get(@PathVariable String bridgeId) {
        return bridges.get(GuestAuthenticationFilter.current(), bridgeId);
    }

    @PostMapping("/api/v1/connections/{id}/bridge")
    public BridgeRoomService.BridgeView request(@PathVariable("id") String connectionId) {
        return bridges.request(GuestAuthenticationFilter.current(), connectionId);
    }

    @PostMapping("/api/v1/bridges/{bridgeId}/accept")
    public BridgeRoomService.BridgeView accept(@PathVariable String bridgeId) {
        return bridges.accept(GuestAuthenticationFilter.current(), bridgeId);
    }

    @PostMapping("/api/v1/bridges/{bridgeId}/decline")
    public Map<String, String> decline(@PathVariable String bridgeId) {
        bridges.decline(GuestAuthenticationFilter.current(), bridgeId);
        return Map.of("status", "DECLINED");
    }

    @DeleteMapping("/api/v1/bridges/{bridgeId}")
    public Map<String, String> cancel(@PathVariable String bridgeId) {
        bridges.cancel(GuestAuthenticationFilter.current(), bridgeId);
        return Map.of("status", "CANCELLED");
    }

    @PostMapping("/api/v1/bridges/{bridgeId}/friend-invites")
    public BridgeRoomService.FriendInviteView friendInvite(@PathVariable String bridgeId) {
        return bridges.createFriendInvite(GuestAuthenticationFilter.current(), bridgeId);
    }

    @PostMapping("/api/v1/bridges/join")
    public Map<String, Object> join(@Valid @RequestBody JoinRequest request) {
        return bridges.join(GuestAuthenticationFilter.current(), request.token());
    }

    @PostMapping("/api/v1/bridges/{bridgeId}/leave")
    public Map<String, String> leave(@PathVariable String bridgeId) {
        bridges.leave(GuestAuthenticationFilter.current(), bridgeId);
        return Map.of("status", "LEFT");
    }

    @PostMapping("/api/v1/bridges/{bridgeId}/close")
    public Map<String, String> close(@PathVariable String bridgeId) {
        bridges.close(GuestAuthenticationFilter.current(), bridgeId);
        return Map.of("status", "CLOSED");
    }

    public record JoinRequest(@NotBlank @Size(min = 20, max = 200) String token) {
    }
}

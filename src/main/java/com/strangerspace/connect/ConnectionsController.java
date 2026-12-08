package com.strangerspace.connect;

import com.strangerspace.guest.GuestAuthenticationFilter;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/connections")
public class ConnectionsController {

    private final ConnectionService connections;

    public ConnectionsController(ConnectionService connections) {
        this.connections = connections;
    }

    @GetMapping
    public List<ConnectionService.ConnectionView> list() {
        return connections.list(GuestAuthenticationFilter.current());
    }

    @GetMapping("/invites/incoming")
    public List<ConnectionService.InviteView> incoming() {
        return connections.incoming(GuestAuthenticationFilter.current());
    }

    @DeleteMapping("/{id}")
    public Map<String, String> remove(@PathVariable("id") String connectionId) {
        connections.remove(GuestAuthenticationFilter.current(), connectionId);
        return Map.of("status", "REMOVED");
    }

    @PostMapping("/{id}/block")
    public Map<String, String> block(@PathVariable("id") String connectionId) {
        connections.block(GuestAuthenticationFilter.current(), connectionId);
        return Map.of("status", "BLOCKED");
    }

    @PostMapping("/{id}/invites")
    public ConnectionService.InviteView invite(@PathVariable("id") String connectionId) {
        return connections.createInvite(GuestAuthenticationFilter.current(), connectionId);
    }

    @PostMapping("/invites/{inviteId}/accept")
    public Map<String, Object> accept(@PathVariable String inviteId) {
        return connections.acceptInvite(GuestAuthenticationFilter.current(), inviteId);
    }

    @PostMapping("/invites/{inviteId}/decline")
    public Map<String, String> decline(@PathVariable String inviteId) {
        connections.declineInvite(GuestAuthenticationFilter.current(), inviteId);
        return Map.of("status", "DECLINED");
    }

    @DeleteMapping("/invites/{inviteId}")
    public Map<String, String> cancel(@PathVariable String inviteId) {
        connections.cancelInvite(GuestAuthenticationFilter.current(), inviteId);
        return Map.of("status", "CANCELLED");
    }
}

package com.strangerspace.connect;

import com.strangerspace.guest.GuestAuthenticationFilter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/rooms/{roomId}/connect-again")
public class ConnectAgainController {

    private final ConnectAgainService connectAgain;

    public ConnectAgainController(ConnectAgainService connectAgain) {
        this.connectAgain = connectAgain;
    }

    @PostMapping
    public Map<String, Object> express(@PathVariable String roomId) {
        return view(connectAgain.express(GuestAuthenticationFilter.current(), roomId));
    }

    @DeleteMapping
    public Map<String, Object> withdraw(@PathVariable String roomId) {
        return view(connectAgain.withdraw(GuestAuthenticationFilter.current(), roomId));
    }

    @GetMapping
    public Map<String, Object> status(@PathVariable String roomId) {
        return view(connectAgain.status(GuestAuthenticationFilter.current(), roomId));
    }

    private static Map<String, Object> view(ConnectAgainService.ConnectStatus status) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("state", status.state());
        body.put("secondsRemaining", status.secondsRemaining());
        if (status.connectionId() != null) {
            body.put("connectionId", status.connectionId());
        }
        return body;
    }
}

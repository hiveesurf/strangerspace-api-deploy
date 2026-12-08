package com.strangerspace.auth;

import com.strangerspace.guest.GuestAuthenticationFilter;
import com.strangerspace.guest.GuestSession;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    @PostMapping("/google")
    public AuthService.UserView google(
            @Valid @RequestBody GoogleLoginRequest body,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        GuestSession guest = GuestAuthenticationFilter.current();
        return auth.loginWithGoogle(guest, body.idToken(), request, response);
    }

    @PostMapping("/test-login")
    public AuthService.UserView testLogin(
            @RequestBody(required = false) TestLoginRequest body,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        GuestSession guest = GuestAuthenticationFilter.current();
        TestLoginRequest safe = body == null ? new TestLoginRequest(null, null) : body;
        return auth.loginForTest(guest, safe.email(), safe.displayName(), request, response);
    }

    @GetMapping("/me")
    public ResponseEntity<?> me() {
        GuestSession guest = GuestAuthenticationFilter.current();
        return UserAccounts.currentOptional()
                .<ResponseEntity<?>>map(user -> ResponseEntity.ok(auth.me(guest)))
                .orElseGet(() -> ResponseEntity.ok(new AuthService.UserView(null, null, null, null, false)));
    }

    @PatchMapping("/me")
    public AuthService.UserView rename(@Valid @RequestBody RenameRequest body) {
        return auth.rename(GuestAuthenticationFilter.current(), body.displayName());
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        auth.logout(request, response);
        return ResponseEntity.noContent().build();
    }

    public record GoogleLoginRequest(@NotBlank @Size(max = 4096) String idToken) {
    }

    public record TestLoginRequest(@Size(max = 320) String email, @Size(max = 120) String displayName) {
    }

    public record RenameRequest(@NotBlank @Size(min = 2, max = 24) String displayName) {
    }
}

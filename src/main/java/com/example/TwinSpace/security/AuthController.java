package com.example.TwinSpace.security;

import com.example.TwinSpace.domain.AppUserRepository;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Sign-in itself is handled by Spring Security at POST /api/auth/login; this reports who is signed in. */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    public record Me(String username, String displayName, String role, String roleLabel, String roleDescription) {}

    private final AppUserRepository users;
    private final boolean demoUsers;

    public AuthController(AppUserRepository users, @Value("${twinspace.demo-users:true}") boolean demoUsers) {
        this.users = users;
        this.demoUsers = demoUsers;
    }

    /** Whether the sign-in page should offer the demo accounts (turn off with twinspace.demo-users=false). */
    @GetMapping("/demo")
    public Map<String, Boolean> demo() {
        return Map.of("demoAccounts", demoUsers);
    }

    /** Also hands the browser a CSRF cookie, which it needs before it can sign in. */
    @GetMapping("/me")
    public Me me(Authentication auth, CsrfToken csrf) {
        csrf.getToken();
        if (auth == null || auth instanceof AnonymousAuthenticationToken || !auth.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Not signed in");
        }
        return users.findByUsernameIgnoreCase(auth.getName())
                .map(u -> new Me(u.username, u.displayName, u.role.name(), u.role.label, u.role.description))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Account no longer exists"));
    }
}

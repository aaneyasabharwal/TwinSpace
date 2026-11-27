package com.example.TwinSpace.security;

import com.example.TwinSpace.domain.AppUserRepository;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.session.HttpSessionEventPublisher;

/**
 * Who may do what:
 * <ul>
 *   <li>Viewer: read everything (dashboard, live feed, history, analytics, forecasts) and ask the assistant.</li>
 *   <li>Operator: as viewer, plus every action that changes the running twin (devices, setpoints, scenarios,
 *       alerts, simulation speed).</li>
 *   <li>Admin: as operator, plus managing the building, floors, rooms, devices and user accounts.</li>
 * </ul>
 * Sign-in is a session cookie; state-changing requests also need the CSRF token from the XSRF-TOKEN cookie.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, SessionRegistry sessions) throws Exception {
        http
            .authorizeHttpRequests(auth -> auth
                // The live feed is an async request; its later dispatches were already authorised.
                .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                .requestMatchers("/api/auth/**").permitAll()
                .requestMatchers("/api/admin/**", "/h2-console/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/**").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/assistant").authenticated()
                .requestMatchers("/api/**").hasAnyRole("OPERATOR", "ADMIN")
                .anyRequest().permitAll())
            .csrf(csrf -> csrf.spa().ignoringRequestMatchers("/h2-console/**"))
            .headers(h -> h.frameOptions(f -> f.sameOrigin()))
            .formLogin(form -> form
                .loginPage("/")
                .loginProcessingUrl("/api/auth/login")
                .successHandler((req, res, a) -> res.setStatus(HttpServletResponse.SC_NO_CONTENT))
                .failureHandler((req, res, e) -> {
                    res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    res.setContentType("application/json");
                    res.getWriter().write(e instanceof org.springframework.security.authentication.DisabledException
                            ? "{\"message\":\"This account has been disabled\"}"
                            : "{\"message\":\"Wrong username or password\"}");
                }))
            .logout(out -> out
                .logoutUrl("/api/auth/logout")
                .logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)))
            .exceptionHandling(ex -> ex.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            // Track sessions so that changing or removing an account signs that person out straight away.
            .sessionManagement(s -> s
                .maximumSessions(-1)
                .sessionRegistry(sessions)
                .expiredSessionStrategy(ev -> ev.getResponse().sendError(HttpServletResponse.SC_UNAUTHORIZED)));
        return http.build();
    }

    @Bean
    UserDetailsService userDetailsService(AppUserRepository users) {
        return username -> users.findByUsernameIgnoreCase(username)
                .map(u -> User.withUsername(u.username)
                        .password(u.passwordHash)
                        .roles(u.role.name())
                        .disabled(!u.enabled)
                        .build())
                .orElseThrow(() -> new UsernameNotFoundException(username));
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SessionRegistry sessionRegistry() {
        return new SessionRegistryImpl();
    }

    @Bean
    HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }
}

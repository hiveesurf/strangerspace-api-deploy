package com.strangerspace.config;

import com.strangerspace.ads.AdServingController;
import com.strangerspace.ads.AdsProperties;
import com.strangerspace.auth.AuthService;
import com.strangerspace.auth.UserAuthenticationFilter;
import com.strangerspace.common.CorrelationFilter;
import com.strangerspace.common.JsonResponses;
import com.strangerspace.guest.GuestAuthentication;
import com.strangerspace.guest.GuestAuthenticationFilter;
import com.strangerspace.guest.GuestSessionService;
import com.strangerspace.streaming.BotCheck;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@EnableMethodSecurity
@EnableConfigurationProperties({AppProperties.class, AdsProperties.class})
public class SecurityConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    UserDetailsService userDetailsService() {
        return new InMemoryUserDetailsManager();
    }

    @Bean
    GuestAuthenticationFilter guestAuthenticationFilter(GuestSessionService sessions) {
        return new GuestAuthenticationFilter(sessions);
    }

    @Bean
    UserAuthenticationFilter userAuthenticationFilter(AuthService auth) {
        return new UserAuthenticationFilter(auth);
    }

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            GuestAuthenticationFilter guestFilter,
            UserAuthenticationFilter userFilter,
            AppProperties properties
    ) throws Exception {
        // Readable by JS (double-submit CSRF). SameSite + Secure so browsers stop rejecting/warning on the cookie.
        CookieCsrfTokenRepository csrfRepository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrfRepository.setCookiePath("/");
        csrfRepository.setCookieCustomizer(cookie -> cookie
                .sameSite("Lax")
                .secure(properties.isCookieSecure()));
        CsrfTokenRequestAttributeHandler csrfHandler = new CsrfTokenRequestAttributeHandler();
        csrfHandler.setCsrfRequestAttributeName(null);
        CsrfAuthenticationStrategy csrfRotation = new CsrfAuthenticationStrategy(csrfRepository);
        csrfRotation.setRequestHandler(csrfHandler);

        http
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfRepository)
                        .csrfTokenRequestHandler(csrfHandler)
                        // Guests are re-authenticated from their cookie on every request; rotating the token each time
                        // races concurrent requests. Only an operator sign-in gets a fresh token.
                        .sessionAuthenticationStrategy((authentication, request, response) -> {
                            if (!(authentication instanceof GuestAuthentication)) {
                                csrfRotation.onAuthentication(authentication, request, response);
                            }
                        })
                        .ignoringRequestMatchers("/api/v1/media/webhooks/livekit"))
                .cors(cors -> cors.configurationSource(corsConfigurationSource(properties)))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .securityContext(context -> context.securityContextRepository(new OperatorSessionContextRepository()))
                .requestCache(cache -> cache.disable())
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers("/actuator/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/csrf").permitAll()
                        .requestMatchers(HttpMethod.HEAD, "/api/v1/csrf").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/guest-sessions").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/config/public", "/api/v1/stats/online").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/ad-inquiries").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/moderation/policy").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/streams").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/streams/*").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/streams/*/thumbnail").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/voice-rooms").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/voice-rooms/*").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/ads", "/api/v1/ads/assets/*").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/ads/*/impression", "/api/v1/ads/*/click", "/api/v1/ads/heartbeat").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/admin/session").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/media/webhooks/livekit").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/ws", "/ws/**").permitAll()
                        .requestMatchers("/api/v1/admin/**").hasAnyRole("ADMIN", "MODERATOR")
                        .requestMatchers("/api/v1/**").hasAuthority("ROLE_GUEST")
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, authException) ->
                                JsonResponses.write(response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required."))
                        .accessDeniedHandler((request, response, denied) ->
                                JsonResponses.write(response, HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN", "You do not have access to this resource.")))
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'"))
                        .frameOptions(frame -> frame.deny())
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                        .contentTypeOptions(content -> {}))
                .addFilterAfter(guestFilter, SecurityContextHolderFilter.class)
                .addFilterAfter(userFilter, GuestAuthenticationFilter.class)
                .addFilterAfter(new CsrfCookieFilter(), org.springframework.security.web.csrf.CsrfFilter.class);
        return http.build();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(AppProperties properties) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(properties.originList());
        configuration.setAllowedHeaders(java.util.List.of("Content-Type", "X-XSRF-TOKEN", "X-Correlation-Id", CorrelationFilter.HEADER, BotCheck.HEADER,
                AdServingController.DEVICE_HEADER, AdServingController.SESSION_HEADER));
        configuration.setAllowedMethods(java.util.List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", configuration);
        source.registerCorsConfiguration("/ws/**", configuration);
        return source;
    }
}

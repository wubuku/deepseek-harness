package org.dddml.scenemill.agentpoc.config;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.dddml.scenemill.agentpoc.auth.DelegatedJwtAuthenticationFilter;
import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.dddml.scenemill.agentpoc.auth.InternalAuthFilter;
import org.dddml.scenemill.agentpoc.auth.UserJwtAuthenticationFilter;
import org.dddml.scenemill.agentpoc.auth.UserJwtService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.nio.charset.StandardCharsets;

/**
 * Production-hardened Spring Security configuration:
 * - `/api/agent/**`: authenticated via HS256 User Bearer JWT (`UserJwtAuthenticationFilter`); zero `X-Demo-*` headers
 * - `/internal/v1/persistence/**`: `ROLE_INTERNAL_WORKER` via `InternalAuthFilter` (dual-key constant-time secret)
 * - `/mcp` and `/internal/agent/llm/**`: `ROLE_DELEGATED_AGENT` via `DelegatedJwtAuthenticationFilter` (no `permitAll`)
 */
@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            AgentPocProperties props,
            UserJwtService userJwtService,
            DelegatedTokenService delegatedTokenService
    ) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(eh -> eh
                        .authenticationEntryPoint((req, res, ex) -> {
                            res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                            res.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            res.setCharacterEncoding(StandardCharsets.UTF_8.name());
                            res.getWriter().write("{\"code\":\"UNAUTHORIZED\",\"message\":\"Authentication required\"}");
                        })
                        .accessDeniedHandler((req, res, ex) -> {
                            res.setStatus(HttpServletResponse.SC_FORBIDDEN);
                            res.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            res.setCharacterEncoding(StandardCharsets.UTF_8.name());
                            res.getWriter().write("{\"code\":\"FORBIDDEN\",\"message\":\"Access denied\"}");
                        })
                )
                .authorizeHttpRequests(auth -> auth
                        // `SseEmitter` completion re-enters on an ASYNC dispatch with an already-committed response.
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/info", "/actuator/prometheus",
                                "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                        .requestMatchers("/mcp", "/internal/agent/llm/**").hasRole("DELEGATED_AGENT")
                        .requestMatchers("/internal/v1/persistence/**").hasRole("INTERNAL_WORKER")
                        .requestMatchers("/api/agent/**").authenticated()
                        .anyRequest().denyAll()
                )
                .addFilterBefore(new InternalAuthFilter(props.internalSecret(), props.previousInternalSecret()),
                        UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(new DelegatedJwtAuthenticationFilter(delegatedTokenService),
                        UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(new UserJwtAuthenticationFilter(userJwtService),
                        UsernamePasswordAuthenticationFilter.class)
                .build();
    }
}

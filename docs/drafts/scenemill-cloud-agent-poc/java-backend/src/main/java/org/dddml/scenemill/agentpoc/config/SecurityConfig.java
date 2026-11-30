package org.dddml.scenemill.agentpoc.config;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.dddml.scenemill.agentpoc.tenant.ScenemillPrincipal;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Spring Security configuration for the PoC:
 * - `/internal/v1/persistence/**`: requires `X-Internal-Worker-Secret`
 * - `/mcp` and `/internal/agent/llm/**`: validated via DelegatedTokenService Bearer JWT inside controllers
 * - `/api/agent/**`: PoC demo header auth (`X-Demo-Tenant-Id`, `X-Demo-User-Id`, `X-Demo-Role`, `X-Demo-Projects`)
 *   representing SceneMill's real `JwtAuthenticationFilter` / `ExternalIdentityAuthenticationFilter`
 */
@Configuration
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, AgentPocProperties props) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // `SseEmitter` completion re-enters the chain on an ASYNC dispatch
                        // with an already-committed response. The initial request was
                        // authenticated; re-authorizing here only truncates the stream.
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/info", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                        .requestMatchers("/mcp", "/internal/agent/llm/**").permitAll()
                        .requestMatchers("/internal/v1/persistence/**").hasRole("INTERNAL_WORKER")
                        .requestMatchers("/api/agent/**").authenticated()
                        .anyRequest().denyAll()
                )
                .addFilterBefore(new PoCAuthFilter(props.internalSecret()), UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    static class PoCAuthFilter extends OncePerRequestFilter {
        private final String internalSecret;

        PoCAuthFilter(String internalSecret) {
            this.internalSecret = internalSecret;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws ServletException, IOException {
            String path = req.getRequestURI();

            if (path.startsWith("/internal/v1/persistence/")) {
                String provided = req.getHeader("X-Internal-Worker-Secret");
                if (internalSecret != null && internalSecret.equals(provided)) {
                    var auth = new UsernamePasswordAuthenticationToken(
                            "dsh-worker",
                            null,
                            List.of(new SimpleGrantedAuthority("ROLE_INTERNAL_WORKER"))
                    );
                    SecurityContextHolder.getContext().setAuthentication(auth);
                }
            } else if (path.startsWith("/api/agent/")) {
                String tenantId = req.getHeader("X-Demo-Tenant-Id");
                String userId = req.getHeader("X-Demo-User-Id");
                String role = req.getHeader("X-Demo-Role");
                String projectsHeader = req.getHeader("X-Demo-Projects");
                if (tenantId != null && !tenantId.isBlank() && userId != null && !userId.isBlank()) {
                    String resolvedRole = (role == null || role.isBlank()) ? "PRODUCER" : role;
                    Set<String> projects = (projectsHeader == null || projectsHeader.isBlank())
                            ? Set.of()
                            : Arrays.stream(projectsHeader.split(",")).map(String::trim).collect(Collectors.toSet());
                    ScenemillPrincipal principal = new ScenemillPrincipal(userId, tenantId, resolvedRole, projects);
                    var auth = new UsernamePasswordAuthenticationToken(
                            principal,
                            null,
                            List.of(new SimpleGrantedAuthority("ROLE_" + resolvedRole))
                    );
                    SecurityContextHolder.getContext().setAuthentication(auth);
                }
            }

            chain.doFilter(req, res);
        }
    }
}

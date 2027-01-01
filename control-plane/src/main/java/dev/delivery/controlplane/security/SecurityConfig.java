package dev.delivery.controlplane.security;

import dev.delivery.controlplane.control.Scope;
import dev.delivery.controlplane.control.ApiErrors;
import dev.delivery.controlplane.security.ScopeGrants.Action;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import jakarta.servlet.DispatcherType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
class SecurityConfig {
    private static final String ROOT = Scope.PATH;

    private AuthorizationManager<RequestAuthorizationContext> scoped(Action... actions) {
        return (auth, ctx) -> {
            var actor = ScopeGrants.from(auth.get());
            var path = ctx.getVariables();
            var request = ctx.getRequest();
            try {
                var scope = new Scope(actor.tenant(), path.get("project"), path.get("environment"));
                if (request.getParameter("tenant") == null && request.getHeader("X-Tenant") == null) {
                    for (var action : actions) {
                        if (actor.allows(scope, action)) {
                            request.setAttribute("scope", scope);
                            return new AuthorizationDecision(true);
                        }
                    }
                }
            } catch (IllegalArgumentException invalidScope) {
                return new AuthorizationDecision(false);
            }
            return new AuthorizationDecision(false);
        };
    }

    @Bean
    OpaqueTokenIntrospector credentials(@Value("${delivery.credentials:}") String file, JsonMapper json) {
        // Local registry only. Read on authentication so removing a token revokes the next request.
        return token -> {
            if (!file.isBlank()) {
                try {
                    var entry = json.readTree(Files.readAllBytes(Path.of(file))).get(token);
                    if (entry != null && entry.isObject()) {
                        var identity = json.treeToValue(entry, ScopeGrants.class);
                        return new DefaultOAuth2AuthenticatedPrincipal(identity.actor(),
                                Map.of("sub", identity.actor(), "identity", identity),
                                List.of(new SimpleGrantedAuthority("SCOPED")));
                    }
                } catch (IOException | JacksonException ex) {
                    // Fail closed without exposing the credential file in diagnostics.
                }
            }
            throw new BadOpaqueTokenException("Unrecognized credential");
        };
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, OpaqueTokenIntrospector credentials, JsonMapper json) throws Exception {
        return http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable()) // Bearer credentials only, no cookie authentication.
                .addFilterBefore(new ObservationLimit(8), BearerTokenAuthenticationFilter.class)
                .oauth2ResourceServer(o -> o.opaqueToken(t -> t.introspector(credentials))
                        .authenticationEntryPoint((req, res, ex) -> ApiErrors.unauthorized(res, json)))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((req, res, ex) -> ApiErrors.unauthorized(res, json))
                        .accessDeniedHandler((req, res, ex) -> ApiErrors.forbidden(res, json)))
                .authorizeHttpRequests(routes -> routes
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.GET, ROOT + "/control", ROOT + "/audit").access(scoped(Action.READ))
                        .requestMatchers(HttpMethod.POST, ROOT + "/preview").access(scoped(Action.READ))
                        .requestMatchers(HttpMethod.PATCH, ROOT + "/control")
                            .access(scoped(Action.CREATE, Action.DISABLE))
                        .requestMatchers(HttpMethod.GET, ROOT + "/snapshot").access(scoped(Action.SNAPSHOT))
                        .anyRequest().denyAll())
                .build();
    }
}

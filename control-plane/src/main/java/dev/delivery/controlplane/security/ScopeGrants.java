package dev.delivery.controlplane.security;

import dev.delivery.controlplane.control.Scope;
import java.util.List;
import java.util.Objects;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;

public record ScopeGrants(String actor, String tenant, List<Grant> grants) {
    public enum Role { VIEWER, DEVELOPER, RELEASE_OPERATOR, ON_CALL, SDK_READER, REPORTER }
    public enum Action { READ, CREATE, TARGET, ENABLE, DISABLE, ARCHIVE, START, PAUSE, RESUME, ABORT, SNAPSHOT, REPORT }
    public record Grant(String project, String environment, Role role) {}

    public ScopeGrants {
        if (actor == null || actor.isBlank() || grants.isEmpty()) {
            throw new IllegalArgumentException("Missing identity or grants");
        }
        grants = List.copyOf(grants);
        for (var grant : grants) {
            new Scope(tenant, grant.project(), grant.environment());
            Objects.requireNonNull(grant.role());
        }
    }

    public static ScopeGrants from(Authentication authentication) {
        if (authentication != null && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof OAuth2AuthenticatedPrincipal principal
                && principal.getAttribute("identity") instanceof ScopeGrants identity) {
            return identity;
        }
        throw new AccessDeniedException("Missing scoped identity");
    }

    public boolean allows(Scope scope, Action action) {
        return tenant.equals(scope.tenant()) && grants.stream().anyMatch(grant ->
                grant.project().equals(scope.project()) && grant.environment().equals(scope.environment())
                        && permitted(grant.role(), scope, action));
    }

    private static boolean permitted(Role role, Scope scope, Action action) {
        return switch (role) {
            case VIEWER -> action == Action.READ;
            case SDK_READER -> action == Action.SNAPSHOT;
            case REPORTER -> action == Action.REPORT;
            case ON_CALL -> switch (action) {
                case READ, PAUSE, ABORT, DISABLE -> true;
                default -> false;
            };
            case DEVELOPER, RELEASE_OPERATOR -> switch (action) {
                case READ -> true;
                case SNAPSHOT, REPORT -> false;
                case ENABLE, TARGET -> scope.isStaging();
                case CREATE, ARCHIVE, START, PAUSE, RESUME, ABORT, DISABLE ->
                        scope.isStaging() || role == Role.RELEASE_OPERATOR;
            };
        };
    }
}

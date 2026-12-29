package com.example.ticketing.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.security.oauth2.jwt.Jwt;

import com.example.ticketing.enums.Role;

/**
 * Who is calling, derived from the decoded JWT. Anonymous callers are
 * representable because
 * {@code GET /api/events/{id}} and the public discovery search are readable
 * without a token.
 */
public record ActorContext(@Nullable UUID userId, Set<Role> roles) {

    private static final ActorContext ANONYMOUS = new ActorContext(null, Set.of());

    public static ActorContext of(@Nullable Jwt jwt) {
        if (jwt == null) {
            return ANONYMOUS;
        }
        List<String> roleNames = jwt.getClaimAsStringList("roles");
        List<Role> parsed = new ArrayList<>();
        if (roleNames != null) {
            for (String roleName : roleNames) {
                parsed.add(Role.valueOf(roleName));
            }
        }
        return new ActorContext(UUID.fromString(jwt.getSubject()), Set.copyOf(parsed));
    }

    public boolean isAuthenticated() {
        return userId != null;
    }

    public boolean isAdmin() {
        return roles.contains(Role.ADMIN);
    }

    public boolean isOwner(UUID ownerId) {
        return ownerId.equals(userId);
    }

    /** ADMIN may manage any event; everyone else only their own. */
    public boolean canManage(UUID ownerId) {
        return isAdmin() || isOwner(ownerId);
    }

}

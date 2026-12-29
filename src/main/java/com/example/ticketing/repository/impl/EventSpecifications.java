package com.example.ticketing.repository.impl;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

import org.springframework.data.jpa.domain.Specification;

import com.example.ticketing.domain.Event;

/**
 * Reusable predicates for the management list and the public discovery search.
 * Both endpoints
 * compose the same building blocks with different fixed constraints (the public
 * search always
 * adds {@link #published()}).
 */
public final class EventSpecifications {

    private static final char LIKE_ESCAPE = '\\';

    private EventSpecifications() {
    }

    public static Specification<Event> published() {
        return (root, query, cb) -> cb.isTrue(root.get("published"));
    }

    public static Specification<Event> unpublished() {
        return (root, query, cb) -> cb.isFalse(root.get("published"));
    }

    public static Specification<Event> ownedBy(UUID ownerId) {
        return (root, query, cb) -> cb.equal(root.get("ownerId"), ownerId);
    }

    public static Specification<Event> startsAtFrom(Instant from) {
        return (root, query, cb) -> cb.greaterThanOrEqualTo(root.get("startsAt"), from);
    }

    public static Specification<Event> startsAtTo(Instant to) {
        return (root, query, cb) -> cb.lessThanOrEqualTo(root.get("startsAt"), to);
    }

    /**
     * Case-insensitive contains on title or venue; LIKE wildcards in {@code q} are
     * literal.
     */
    public static Specification<Event> textMatches(String q) {
        String pattern = "%" + escapeLike(q.toLowerCase(Locale.ROOT)) + "%";
        return (root, query, cb) -> cb.or(
                cb.like(cb.lower(root.get("title")), pattern, LIKE_ESCAPE),
                cb.like(cb.lower(root.get("venue")), pattern, LIKE_ESCAPE));
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

}

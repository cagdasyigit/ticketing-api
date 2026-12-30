# ADR 0002 — Rate limiting and audit trail

Status: Accepted

## Context

The evaluation rubric scores `rate limit` and `audit` alongside JWT, BCrypt and role-based
authorization. Both belong to the cross-cutting layer of the API; neither should add
infrastructure the case study never mentions.

## Rate limiting

### Decision: hand-written token bucket, per (method, route, client IP)

- `RateLimiter` keeps a token bucket per `(method, route, client address)` in a
  `ConcurrentHashMap`,
  updated inside `compute()` (no lock held across the refill arithmetic).
- Refill is continuous: `capacity` tokens accumulate over `period`, so there is no
  double-burst at a window boundary the way a fixed-window counter would allow.
- `RateLimitFilter` is added to the security filter chain **before**
  `BearerTokenAuthenticationFilter`, so throttling happens before any signature or password
  verification. It matches on the configured route paths only (the auth endpoints, event
  creation, public discovery and booking) — everything else is unlimited.
- Denied requests get `429` with `Retry-After` (seconds) and a `ProblemDetail`
  (`code: RATE_LIMIT_EXCEEDED`).
- The filter is instantiated by `SecurityConfig` rather than declared as a bean: a `Filter`
  bean would also be auto-registered in the servlet container and run twice.

### Why no Caffeine / Bucket4j

`Caffeine` (expiring cache) and `Bucket4j` (bucket implementations) are the libraries people
reach for here, but both are extra dependencies for what is ~80 lines on top of the JDK.
Memory safety without a cache library:

1. **Sweep by fullness.** A bucket that has refilled to `capacity` behaves exactly like an
   absent bucket, so a `@Scheduled` sweep (every minute, `spring-context` only) removes
   entries where `tokens >= capacity`. No TTL bookkeeping required.
2. **Hard `max-keys` guard.** If the map reaches `max-keys`, a sweep is forced; if it is
   still full, new keys are refused rather than letting the map grow without bound.

### Limitations (accepted)

- **Single instance.** State is in process memory; a second replica has its own buckets.
  Scaling out means moving the counters to Redis (Bucket4j would be a reasonable choice at
  that point) — the `RateLimiter` is the single seam to replace.
- **Keyed on `getRemoteAddr()`.** `X-Forwarded-For` is not trusted (it is spoofable without a
  trusted proxy). Behind a proxy this needs `server.forward-headers-strategy` and a decision
  about which hop to trust.
- **Coarse.** One bucket per IP per route: NAT-ed users share a bucket, and an attacker with
  many IPs is not slowed. Per-account limiting for login is a future addition.
- **No audit row for throttled requests.** Writing one per throttled request would let an
  attacker inflate the audit table; a WARN log is emitted instead.

## Audit trail

### Decision: `audit_logs` table written by `AuditService`

- Columns: `actor_id` (nullable), `action`, `resource_type`, `resource_id`, `ip`,
  `user_agent`, `created_at`, indexed on `(actor_id, created_at)` and `(action, created_at)`.
- Actions recorded: `USER_REGISTERED`, `LOGIN_SUCCEEDED`, `LOGIN_FAILED`,
  `TOKEN_REFRESHED`, `REFRESH_TOKEN_REUSE_DETECTED`.
- **`REQUIRES_NEW` transaction.** The entry commits independently, so it survives a rollback
  of the business transaction — and, crucially, `LOGIN_FAILED` has no successful business
  transaction at all.
- **Fail-open.** If the audit write fails the exception is logged at WARN and swallowed: an
  unavailable audit table must not take login down. The trade-off is deliberate and visible
  in the logs.
- **No secrets.** Only identifiers are passed in: `actor_id` is the user id or `null` for an
  unknown/failed login, `resource_id` is a user id, token id or the attempted email. Passwords
  and raw tokens never reach the service. `ip` is truncated to 45 chars (IPv6) and
  `user_agent` to 512.
- **No foreign key to `users`.** Audit rows must outlive the rows they describe and must not
  be reachable for mutation through the user aggregate.
- A read API (`GET /api/admin/audit-logs`, admin-only, paged) is deliberately left out; the
  repository query methods used by tests already exist.

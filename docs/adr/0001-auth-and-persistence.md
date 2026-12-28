# ADR 0001 — Authentication design and persistence choice

Status: Accepted (Phase 1)

## Context

The platform needs registration, login and refresh-token flows; JWT-based, role-aware
authorization for `ADMIN` / `ORGANIZER` / `CUSTOMER`; and a database that keeps the project
runnable with no external infrastructure. The case study asks for integration tests against
H2. Redis is not mentioned anywhere in the brief, so a session store is not assumed.

## Decisions

### 1. Persistence: H2 + Flyway, `ddl-auto: validate`

- **Dev:** file-based H2 (`./data/ticketing`). **Tests:** in-memory H2.
- **Schema ownership:** Flyway migrations (`V1__auth_schema.sql`, `V2__audit_logs.sql`);
  Hibernate runs with `ddl-auto: validate` so the mappings can never silently diverge from
  the schema.
- **Portability:** DDL sticks to `uuid`, `varchar(n)` and `timestamp(6) with time zone`, which
  H2 and PostgreSQL both accept, so switching to Postgres is a driver + datasource +
  `flyway-database-postgresql` change (plus a new migration if anything dialect-specific is
  ever needed).
- **PGlite was rejected:** it is a WASM/JavaScript build of Postgres with no JVM binding.
- **Testcontainers/Postgres was rejected:** it adds a Docker requirement to every build in
  exchange for realism the case study does not ask for.

### 2. Access tokens: stateless JWT (HS256), 15 minutes

- Issued by `JwtService` via `NimbusJwtEncoder`; verified by Spring Security's OAuth 2.0
  resource server (`NimbusJwtDecoder`), so there is no custom filter on the request path.
- Claims: `sub` (user id), `email`, `roles`, `jti`, `iss`, `aud`, `iat`, `exp`.
- The decoder validates **signature, `exp`/`nbf` (30 s clock skew), `iss` and `aud`** — the
  decoder is the single definition of "valid token".
- `roles` is mapped to `ROLE_*` authorities by `JwtAuthenticationConverter`.
- **HS256 over RS256:** one process both signs and verifies, so asymmetric keys add key
  management with no benefit here. `JwtConfig` is the only class that would change for RS256.
- The secret is a base64 property and **fails startup** if it decodes to fewer than 32 bytes.
  The checked-in default is explicitly dev-only; `JWT_SECRET` overrides it.

### 3. Refresh tokens: opaque, hashed, rotating, with reuse detection

- 256 random bits from `SecureRandom`, Base64URL-encoded; only the **SHA-256 hex digest** is
  persisted. A fast deterministic hash is correct here because the input is high-entropy —
  BCrypt would be slow and, being salted, unusable as a lookup key.
- Every login creates a token _family_ (`family_id`). `POST /api/auth/refresh`:
  1. looks the hash up; unknown → 401;
  2. already revoked → **treat as leak**, revoke the entire family, audit, 401;
  3. expired → 401;
  4. revokes the presented row with `... where token_hash = ? and revoked_at is null` and
     requires exactly one row updated — two concurrent refreshes cannot both succeed;
  5. inserts the successor in the same family and returns it.
- Rotation therefore makes refresh tokens single-use; a stolen token is detectable because
  the legitimate client's next use hits a revoked row.
- **Not a stateless refresh JWT:** that would make revocation impossible. **Not Redis:**
  the case study never mentions it, and one extra datastore is not justified for a single
  node.
- `RefreshTokenService` deliberately has no `@Transactional`: when reuse is detected we
  revoke the family and _then_ throw, and an enclosing transaction would roll the revocation
  back. Each repository call is its own transaction.

### 4. No server-side sessions; CSRF disabled

- `SessionCreationPolicy.STATELESS`, no cookies, credentials only in the `Authorization:
Bearer` header — which also removes the CSRF surface. Should tokens ever move to cookies,
  CSRF protection must come back.
- **Known limitation:** an access token cannot be revoked before it expires (≤ 15 min). The
  refresh token family is the revocation point.

### 5. Passwords: BCrypt, cost 12

- `BCryptPasswordEncoder(12)` behind a `PasswordEncoder` bean.
- Request validation caps passwords at 72 characters because BCrypt ignores input beyond
  72 bytes; without the cap two different long passwords could authenticate each other.
- Login goes through `AuthenticationManager` / `DaoAuthenticationProvider` rather than a
  manual `matches()` call: it performs a dummy hash check for unknown emails, so response
  time does not leak whether an account exists. The response body is identical either way.

### 6. Roles

- `ADMIN` can never be self-assigned at registration. `CUSTOMER` (default) and `ORGANIZER`
  can, because an event platform lets anyone become an organizer. Elevation to `ADMIN` is
  out-of-band (seed data / future admin endpoint).

### 7. Error model: RFC 9457 `application/problem+json`

- `ProblemDetail` with a stable `type` URI, a machine-readable `code` extension derived from
  the `ErrorCode` enum, and `instance` = request path.
- The same `ProblemDetailWriter` produces bodies for the MVC advice, the security entry
  point / access denied handler and the rate limit filter, so a 401 from the filter chain and
  a 401 from a controller look identical.
- Security exceptions (`AccessDeniedException`, `AuthenticationException`) are re-thrown by
  the advice so `ExceptionTranslationFilter` can render them; catching them would turn a
  403 into a 500.

### 8. Layering

`controller` (HTTP, validation, `ClientRequestContext`) → `service` (transactions, rules) →
`repository` (Spring Data JPA) → `domain` (entities with behaviour, no setters). DTOs are
records; entities never leave the service layer.

# Ticketing & Reservation API

Event platform backend: organizers publish events, customers reserve seats (never oversold),
requests are idempotent, and every call is authenticated with a JWT and authorized by role.

**Status:** Phase 2 complete — authentication, authorization, rate limiting and audit trail
(Phase 1) plus event management with draft revisions, public discovery and optimistic-lock
concurrency (Phase 2). Reservations, idempotency and the no-oversell work follow next.

## Stack

|             |                                                               |
| ----------- | ------------------------------------------------------------- |
| Java        | 21                                                            |
| Framework   | Spring Boot 4.2.1 (Spring Framework 7.1, Spring Security 7.2) |
| Persistence | Spring Data JPA / Hibernate 7, H2, Flyway                     |
| Build       | Gradle 9 (wrapper included)                                   |

## Getting started

```bash
./gradlew bootRun      # starts on :8080, creates ./data/ticketing (H2 file DB)
./gradlew test         # 96 tests: unit, integration, concurrency, security, rate limit
./gradlew build        # compile + test + assemble
```

No Docker, no external services. Flyway creates the schema on first start and Hibernate
validates the mappings against it.

To run with your own signing key: `JWT_SECRET=<base64, ≥32 bytes> ./gradlew bootRun`.

## Seed users

Created on startup by `SeedUsersRunner` (idempotent; disable with `app.seed.enabled=false`).

| Email                       | Password         | Role      |
| --------------------------- | ---------------- | --------- |
| `admin@ticketing.local`     | `Admin1234!`     | ADMIN     |
| `organizer@ticketing.local` | `Organizer1234!` | ORGANIZER |
| `customer@ticketing.local`  | `Customer1234!`  | CUSTOMER  |

## API

### Authentication & users (Phase 1)

| Method | Path                 | Auth                           | Description                                   |
| ------ | -------------------- | ------------------------------ | --------------------------------------------- |
| POST   | `/api/auth/register` | public                         | Register. `201` + `Location: /api/users/{id}` |
| POST   | `/api/auth/login`    | public                         | Issue access + refresh token                  |
| POST   | `/api/auth/refresh`  | public (refresh token in body) | Rotate refresh token, issue new pair          |
| GET    | `/api/users/me`      | Bearer                         | Current user                                  |
| GET    | `/api/users/{id}`    | Bearer                         | Self or ADMIN                                 |

Role rules: `ADMIN` has full access; `CUSTOMER` may only read their own profile;
`ORGANIZER` gets no user privileges.
Registration can self-assign `CUSTOMER` (default) or `ORGANIZER`; `ADMIN` is rejected with
`400 INVALID_REQUEST`.

### Events (Phase 2)

| Method | Path                       | Auth              | Description                                                                      |
| ------ | -------------------------- | ----------------- | -------------------------------------------------------------------------------- |
| POST   | `/api/events`              | ORGANIZER / ADMIN | Create a draft event. `201` + `Location: /api/events/{id}`                       |
| PUT    | `/api/events/{id}`         | owner or ADMIN    | Replace content — in place if unpublished, into a **pending draft** if published |
| POST   | `/api/events/{id}/publish` | owner or ADMIN    | Publish the event, or apply its pending draft                                    |
| GET    | `/api/events`              | ORGANIZER / ADMIN | Management list: organiser sees own events, ADMIN sees all                       |
| GET    | `/api/events/{id}`         | public            | Uniform detail; unpublished → 404 unless owner/ADMIN                             |
| GET    | `/api/events/public`       | public            | Published discovery: `from`, `to`, `q`                                           |

| Endpoint                 | anon                | CUSTOMER | ORGANIZER (owner) | ORGANIZER (other)   | ADMIN |
| ------------------------ | ------------------- | -------- | ----------------- | ------------------- | ----- |
| `POST /api/events`       | 401                 | 403      | 201               | 201                 | 201   |
| `PUT /api/events/{id}`   | 401                 | 403      | 200               | 403                 | 200   |
| `POST .../publish`       | 401                 | 403      | 200               | 403                 | 200   |
| `GET /api/events`        | 401                 | 403      | own only          | own only            | all   |
| `GET /api/events/{id}`   | 200 published / 404 | same     | 200               | 200 published / 404 | 200   |
| `GET /api/events/public` | 200                 | 200      | 200               | 200                 | 200   |

Management list filters: `ownerId` (ADMIN only — an ORGANIZER passing someone else's id gets
403), `published`, `q`, `from`, `to`. `from`/`to` are an inclusive window on `startsAt`
(ISO-8601 instants). Paging: `page`, `size` (default 20, max 100), `sort` whitelist
`startsAt | capacity | title | createdAt | updatedAt | publishedAt`. Public discovery
returns the same envelope with `EventResponse` items and always restricts to published events.

### Event lifecycle and draft revisions

```bash
# create a draft (owner = authenticated organiser)
curl -X POST localhost:8080/api/events -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"title":"Jazz Night","venue":"Blue Hall","startsAt":"2027-01-10T19:00:00Z","endsAt":"2027-01-10T22:00:00Z","capacity":100}'

# publish: the event becomes readable by anyone
curl -X POST localhost:8080/api/events/$ID/publish -H "Authorization: Bearer $TOKEN"

# edit a published event: the live row is untouched, a pending draft is created
curl -X PUT localhost:8080/api/events/$ID -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"title":"Jazz Night (revised)","venue":"New Hall","startsAt":"2027-01-10T19:00:00Z","endsAt":"2027-01-10T22:00:00Z","capacity":250}'

# publish again: the draft replaces the live content and is removed
curl -X POST localhost:8080/api/events/$ID/publish -H "Authorization: Bearer $TOKEN"
```

- **Published content is immutable to the public.** `PUT` on a published event writes a single
  pending draft (`pendingDraft` in management responses); `GET /api/events/{id}` and
  `/api/events/public` keep serving the live content until the owner publishes again.
  Repeated `PUT`s update the same draft. Publishing with no pending draft → `409
EVENT_ALREADY_PUBLISHED`.
- **One response shape per endpoint.** `GET /api/events/{id}` returns `EventResponse` to
  everybody; `POST`/`PUT`/publish/management list return `ManagedEventResponse` (live fields +
  nullable `pendingDraft`), which only owner/admin endpoints can reach.
- **Optimistic locking.** `Event.version` (and the draft's own `version`) rejects concurrent
  writes with `409 CONCURRENT_MODIFICATION`; concurrent publishes of one event have exactly
  one winner. Publish also rejects an event whose `startsAt` has passed (`400`).
- **Timestamps.** `createdAt`, `updatedAt` move with live-row changes; `publishedAt` is when
  the currently live content was published. Draft edits do not touch them.

## Auth flow

```bash
# 1. register
curl -X POST localhost:8080/api/auth/register -H 'Content-Type: application/json' \
  -d '{"email":"new@example.com","password":"Password123!"}'

# 2. login → { accessToken, refreshToken, tokenType, expiresInSeconds, refreshExpiresInSeconds }
curl -X POST localhost:8080/api/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"customer@ticketing.local","password":"Customer1234!"}'

# 3. call a protected endpoint
curl localhost:8080/api/users/me -H "Authorization: Bearer $ACCESS_TOKEN"

# 4. rotate (the old refresh token dies immediately)
curl -X POST localhost:8080/api/auth/refresh -H 'Content-Type: application/json' \
  -d '{"refreshToken":"<refresh token>"}'
```

Sample access token (header and payload decoded; signature omitted):

```jsonc
// header
{ "alg": "HS256" }
// payload
{
  "iss": "https://api.ticketing.example",
  "aud": "ticketing-api",
  "sub": "a1f153e1-454f-434f-8d5b-ee85386b7818",   // user id
  "email": "customer@ticketing.local",
  "roles": ["CUSTOMER"],
  "jti": "6f2f2ad3-1b1e-4c14-9f0b-3f9e6d5a2c77",
  "iat": 1798442920,
  "exp": 1798443820                                 // iat + 15 minutes
}
```

**Why the refresh token is opaque.** It is 256 random bits, returned once and stored
server-side only as a SHA-256 hash. Each login opens a token _family_; every refresh revokes
the presented token and issues its successor in the same family. Presenting an
already-rotated token is treated as a leak and **revokes the whole family**, so the attacker's
copy and the legitimate successor both stop working.

## Errors

All failures — including 401/403 from the security filter chain and 429 from the rate
limiter — use RFC 9457 `application/problem+json`:

```json
{
  "type": "https://api.ticketing.example/problems/email-already-registered",
  "title": "Email is already registered",
  "status": 409,
  "detail": "Email is already registered",
  "instance": "/api/auth/register",
  "code": "EMAIL_ALREADY_REGISTERED"
}
```

`code` is the stable contract. Validation failures add an `errors` array of
`{field, message}`. `401` responses also carry `WWW-Authenticate: Bearer`. Event codes:
`EVENT_NOT_FOUND` (404), `EVENT_ALREADY_PUBLISHED` (409), `CONCURRENT_MODIFICATION` (409,
retryable).

## Rate limiting and audit

| Route                     | Burst | Refill      |
| ------------------------- | ----- | ----------- |
| `POST /api/auth/login`    | 5     | 5 / minute  |
| `POST /api/auth/register` | 3     | 3 / hour    |
| `POST /api/auth/refresh`  | 10    | 10 / minute |
| `POST /api/events`        | 30    | 30 / minute |
| `GET /api/events/public`  | 60    | 60 / minute |

Token bucket per `(method, route, client address)`, in-memory (no extra dependencies, no
Redis). Rules may name an HTTP method, so the creation limit does not throttle `GET
/api/events`. Over the limit → `429`, `Retry-After: <seconds>`, `code: RATE_LIMIT_EXCEEDED`.

Audited events: `USER_REGISTERED`, `LOGIN_SUCCEEDED`, `LOGIN_FAILED` (actor `null`),
`TOKEN_REFRESHED`, `REFRESH_TOKEN_REUSE_DETECTED`, `EVENT_CREATED`, `EVENT_UPDATED`,
`EVENT_PUBLISHED`. The write happens in its own transaction and is fail-open; it never stores
passwords, tokens or event content.

## Configuration

| Property                                 | Default                                           | Notes                                         |
| ---------------------------------------- | ------------------------------------------------- | --------------------------------------------- |
| `app.security.jwt.secret`                | dev-only default                                  | base64, ≥32 bytes, override with `JWT_SECRET` |
| `app.security.jwt.issuer` / `audience`   | `https://api.ticketing.example` / `ticketing-api` | both validated on every token                 |
| `app.security.jwt.access-ttl`            | `15m`                                             |                                               |
| `app.security.jwt.refresh-ttl`           | `7d`                                              |                                               |
| `app.security.jwt.clock-skew`            | `30s`                                             |                                               |
| `app.security.rate-limit.rules.*`        | see above                                         | per-route `method`, `capacity`, `period`      |
| `app.security.rate-limit.max-keys`       | `10000`                                           | memory bound for the bucket map               |
| `spring.data.web.pageable.max-page-size` | `100`                                             | upper bound for `size` on paged endpoints     |
| `app.seed.enabled`                       | `true`                                            | seed users on startup                         |

## Tests

| Class                     | Kind                       | Covers                                                                 |
| ------------------------- | -------------------------- | ---------------------------------------------------------------------- |
| `JwtServiceTest`          | unit                       | claims, expiry, tampered signature, wrong key/audience, weak secret    |
| `RefreshTokenServiceTest` | unit (Mockito)             | hashing, rotation, reuse → family revoke, expiry, rotation race        |
| `RateLimiterTest`         | unit                       | burst, continuous refill, per-key isolation, sweep, `max-keys`         |
| `AuthServiceTest`         | unit (Mockito)             | duplicate email, ADMIN self-assign, uniform login failure, audit calls |
| `AuthFlowIT`              | integration (H2 + MockMvc) | full flow, ProblemDetail shapes, rotation/reuse, audit content         |
| `RoleAccessIT`            | security                   | self-or-ADMIN rule: 200 / 403 / 401 cases                              |
| `RateLimitIT`             | integration                | 429 + `Retry-After` after the burst                                    |
| `EventServiceTest`        | unit (Mockito)             | ownership 403/404, update & publish branches, draft rules, validation  |
| `EventFlowIT`             | integration (H2 + MockMvc) | lifecycle incl. draft round trip, error shapes, paging, audit trail    |
| `EventDiscoveryIT`        | integration                | published-only, window, `q` on title/venue, literal wildcards, paging  |
| `EventSecurityIT`         | security                   | full role matrix and draft visibility                                  |
| `EventConcurrencyIT`      | concurrency (real HTTP)    | publish race = one winner; concurrent `PUT` → 200/409, never a 5xx     |

## Project layout

```
src/main/java/com/example/ticketing
├── config/      SecurityConfig, JwtConfig, JwtProperties, ClockConfig, SeedUsersRunner
├── controller/  AuthController, UserController, EventController
├── service/     AuthService, JwtService, RefreshTokenService, AppUserDetailsService, EventService
├── repository/  UserRepository, RefreshTokenRepository, AuditLogRepository,
│                EventRepository, EventDraftRepository (interfaces only)
│   └── impl/    EventSpecifications
├── domain/      User, RefreshToken, AuditLog, Event, EventDraft (entities)
├── enums/       Role, AuditAction
├── dto/         request/response records, ClientRequestContext, PageResponse
├── exception/   ErrorCode, ApiException hierarchy, GlobalExceptionHandler, ProblemDetailWriter
├── security/    ProblemDetail entry point and access denied handler, ActorContext
├── ratelimit/   RateLimiter, RateLimitFilter, RateLimitProperties
└── audit/       AuditService
src/main/resources/db/migration   V1__auth_schema.sql … V4__event_drafts.sql
```

Layering: controller → service → repository/domain. Entities never leave the service layer;
DTOs are records; `ClientRequestContext` keeps servlet types out of services.

## Design decisions

- [ADR 0001 — authentication design and persistence](docs/adr/0001-auth-and-persistence.md)
- [ADR 0002 — rate limiting and audit trail](docs/adr/0002-rate-limit-and-audit.md)
- [ADR 0003 — event model, draft revisions and authorization](docs/adr/0003-event-model-and-authorization.md)

## Roadmap

- ~~Phase 2: events (create, update, publish, management list, public discovery)~~
- Phase 3: reservations with `Idempotency-Key`, confirm/cancel, no-oversell concurrency tests
- Phase 4: Actuator, OpenAPI (springdoc), docker-compose, README final pass

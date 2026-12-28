# Ticketing & Reservation API

Event platform backend: organizers publish events, customers reserve seats (never oversold),
requests are idempotent, and every call is authenticated with a JWT and authorized by role.

**Status:** Phase 1 complete — registration, login, refresh-token rotation, JWT authorization,
role-based access rules, rate limiting and audit trail. Events, reservations, idempotency and
concurrency work follow in the next phases.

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
./gradlew test         # 46 tests: unit, integration, security, rate limit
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

## API — Phase 1

| Method | Path                 | Auth                           | Description                                   |
| ------ | -------------------- | ------------------------------ | --------------------------------------------- |
| POST   | `/api/auth/register` | public                         | Register. `201` + `Location: /api/users/{id}` |
| POST   | `/api/auth/login`    | public                         | Issue access + refresh token                  |
| POST   | `/api/auth/refresh`  | public (refresh token in body) | Rotate refresh token, issue new pair          |
| GET    | `/api/users/me`      | Bearer                         | Current user                                  |
| GET    | `/api/users/{id}`    | Bearer                         | Self or ADMIN                                 |

Role rules: `ADMIN` has full access; `CUSTOMER` may only read their own profile;
`ORGANIZER` gets no user privileges (it gains event privileges in the next phase).
Registration can self-assign `CUSTOMER` (default) or `ORGANIZER`; `ADMIN` is rejected with
`400 INVALID_REQUEST`.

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
`{field, message}`. `401` responses also carry `WWW-Authenticate: Bearer`.

## Rate limiting and audit

| Route                     | Burst | Refill      |
| ------------------------- | ----- | ----------- |
| `POST /api/auth/login`    | 5     | 5 / minute  |
| `POST /api/auth/register` | 3     | 3 / hour    |
| `POST /api/auth/refresh`  | 10    | 10 / minute |

Token bucket per `(route, client address)`, in-memory (no extra dependencies, no Redis).
Over the limit → `429`, `Retry-After: <seconds>`, `code: RATE_LIMIT_EXCEEDED`.

Auth events are written to `audit_logs`: `USER_REGISTERED`, `LOGIN_SUCCEEDED`,
`LOGIN_FAILED` (actor `null`), `TOKEN_REFRESHED`, `REFRESH_TOKEN_REUSE_DETECTED`. The write
happens in its own transaction and is fail-open; it never stores passwords or tokens.

## Configuration

| Property                               | Default                                           | Notes                                         |
| -------------------------------------- | ------------------------------------------------- | --------------------------------------------- |
| `app.security.jwt.secret`              | dev-only default                                  | base64, ≥32 bytes, override with `JWT_SECRET` |
| `app.security.jwt.issuer` / `audience` | `https://api.ticketing.example` / `ticketing-api` | both validated on every token                 |
| `app.security.jwt.access-ttl`          | `15m`                                             |                                               |
| `app.security.jwt.refresh-ttl`         | `7d`                                              |                                               |
| `app.security.jwt.clock-skew`          | `30s`                                             |                                               |
| `app.security.rate-limit.rules.*`      | see above                                         | per-route `capacity` + `period`               |
| `app.security.rate-limit.max-keys`     | `10000`                                           | memory bound for the bucket map               |
| `app.seed.enabled`                     | `true`                                            | seed users on startup                         |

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

## Project layout

```
src/main/java/com/example/ticketing
├── config/      SecurityConfig, JwtConfig, JwtProperties, ClockConfig, SeedUsersRunner
├── controller/  AuthController, UserController
├── service/     AuthService, JwtService, RefreshTokenService, AppUserDetailsService
├── repository/  UserRepository, RefreshTokenRepository, AuditLogRepository
├── domain/      User, Role, RefreshToken, AuditLog, AuditAction
├── dto/         request/response records, ClientRequestContext
├── exception/   ErrorCode, ApiException hierarchy, GlobalExceptionHandler, ProblemDetailWriter
├── security/    ProblemDetail entry point and access denied handler
├── ratelimit/   RateLimiter, RateLimitFilter, RateLimitProperties
└── audit/       AuditService
src/main/resources/db/migration   V1__auth_schema.sql, V2__audit_logs.sql
```

Layering: controller → service → repository/domain. Entities never leave the service layer;
DTOs are records; `ClientRequestContext` keeps servlet types out of services.

## Design decisions

- [ADR 0001 — authentication design and persistence](docs/adr/0001-auth-and-persistence.md)
- [ADR 0002 — rate limiting and audit trail](docs/adr/0002-rate-limit-and-audit.md)

## Roadmap

- Phase 2: events (CRUD, publish, public discovery with filters)
- Phase 3: reservations with `Idempotency-Key`, confirm/cancel, no-oversell concurrency tests
- Phase 4: Actuator, OpenAPI (springdoc), docker-compose, README final pass

# Ticketing & Reservation API

Event platform backend: organizers publish events, customers reserve seats (never oversold),
requests are idempotent, and every call is authenticated with a JWT and authorized by role.

**Contents:** [Stack](#stack) · [Getting started](#getting-started) ·
[Run with Docker](#run-with-docker) · [API documentation](#api-documentation-swagger-ui) ·
[Actuator](#actuator) · [Seed users](#seed-users) · [API](#api) ·
[Data model](#data-model) · [Architecture](#architecture) · [Errors](#errors) ·
[Rate limiting and audit](#rate-limiting-and-audit) · [Configuration](#configuration) ·
[Tests](#tests) · [Project layout](#project-layout) · [Design decisions](#design-decisions)

## Stack

|             |                                                               |
| ----------- | ------------------------------------------------------------- |
| Java        | 21                                                            |
| Framework   | Spring Boot 4.2.1 (Spring Framework 7.1, Spring Security 7.2) |
| Persistence | Spring Data JPA / Hibernate 7, H2, Flyway                     |
| API docs    | springdoc-openapi 3.3.1 (OpenAPI 3.1 + Swagger UI)            |
| Operations  | Spring Boot Actuator + Micrometer, Docker (multi-stage image) |
| Build       | Gradle 9 (wrapper included)                                   |

## Getting started

Requires JDK 21. Dependencies, the Gradle wrapper and an embedded H2 database all come with the
repository — there is no Docker, database or broker to install.

```bash
./gradlew bootRun      # start on http://localhost:8080, creates the H2 file DB under ./data
./gradlew test         # 211 tests: unit, integration, security, concurrency, docs, actuator
./gradlew build        # compile + test + assemble
```

- **Local database:** `./data/ticketing.mv.db`. Delete the `./data` folder to start from an
  empty schema; the seed users are recreated on the next start.
- **Schema:** Flyway owns it. Migrations run on startup from `src/main/resources/db/migration`
  and Hibernate only validates the mappings against the result (`ddl-auto: validate`).
- **Signing key:** `JWT_SECRET=<base64, ≥32 bytes> ./gradlew bootRun` replaces the dev-only
  default.
- **One test class:** `./gradlew test --tests 'com.example.ticketing.event.EventFlowIT'`.
- **Tests and data:** tests never touch `./data` — they run against an in-memory H2 (`test`
  profile), and the concurrency tests additionally start the real server on a random port.
- **Interactive docs:** <http://localhost:8080/swagger-ui.html> (see
  [API documentation](#api-documentation-swagger-ui)).
- **Operational endpoints:** <http://localhost:8080/actuator/health> (see
  [Actuator](#actuator)).

## Run with Docker

```bash
docker compose up --build -d     # build the image, start it on http://localhost:8080
docker compose ps                # api … (healthy)
docker compose logs -f api
docker compose down              # stop, keep the data volume
docker compose down -v           # stop and delete the H2 volume
```

The image is a two-stage build: `eclipse-temurin:21-jdk` runs the Gradle wrapper
(`bootJar -x test`), and `eclipse-temurin:21-jre-alpine` runs the jar as the unprivileged user
`spring`. Tests are not run inside the image — `./gradlew build` does that on the host.

- **Configuration is environment-only**, so the same image runs anywhere: `JWT_SECRET`
  (override it: `JWT_SECRET=$(openssl rand -base64 32) docker compose up`),
  `SPRING_DATASOURCE_URL` (points at the volume below) and `APP_SEED_ENABLED`.
- **Data** lives in the named volume `ticketing-data` mounted at `/app/data`, so
  `docker compose down` keeps it and `docker compose down -v` resets it.
- **Health:** the container healthcheck calls `/actuator/health/readiness` — the same endpoint
  a Kubernetes probe would use.
- **Without compose:** `docker build -t ticketing-api:local .` then
  `docker run --rm -p 8080:8080 -e JWT_SECRET=<base64 key> ticketing-api:local`.
- **One replica only.** The database is an H2 file and the rate-limit buckets live in memory,
  so a second container would share neither.

## API documentation (Swagger UI)

| URL                 | What it is                                             |
| ------------------- | ------------------------------------------------------ |
| `/swagger-ui.html`  | Interactive UI (redirects to `/swagger-ui/index.html`) |
| `/v3/api-docs`      | OpenAPI 3.1 description as JSON                        |
| `/v3/api-docs.yaml` | Same description as YAML                               |

Both the UI and the description are readable **without** a token — the page is only
documentation, and the endpoints it calls still require one. To call protected endpoints from
the UI:

1. `POST /api/auth/login` with a seeded account (see [Seed users](#seed-users)); the
   "Try it out" response contains the `accessToken`.
2. Click **Authorize**, paste the bare token (no `Bearer ` prefix) and confirm.
3. Protected operations now send `Authorization: Bearer <token>`.

"Try it out" is enabled on every operation, and the pasted token survives a page reload
(`persistAuthorization`).

The description is generated from the controllers, so it cannot drift from the code:
`@Tag` groups the endpoints (Auth, Users, Events, Reservations), `@Operation` supplies the
summaries, `@SecurityRequirement(name = "bearerAuth")` puts the padlock on the operations that
need a token (public ones stay unmarked), `Idempotency-Key` is documented as a required header
on booking, and `Pageable` is expanded into `page` / `size` / `sort` query parameters.

Typography and spacing of the page itself are tweaked in
`src/main/resources/swagger-ui/custom.css`; `SwaggerUiStyleConfig` inlines that stylesheet
into the Swagger UI `index.html` (a `ResourceTransformer` wrapper around springdoc's own), so
there is no extra HTTP request and no extra path to permit in the security config. The
overrides cover the heading block (font stack, title size and version chips, line height,
spacing, inline-code chips), the Servers/Authorize separator and the tag headings.

Swagger ships enabled for local use. To switch it off (for example in a production profile):

```yaml
springdoc:
  api-docs:
    enabled: false
  swagger-ui:
    enabled: false
```

## Actuator

| Endpoint                         | Auth   | What it returns                                                                   |
| -------------------------------- | ------ | --------------------------------------------------------------------------------- |
| `GET /actuator/health`           | public | `{"status":"UP","groups":["liveness","readiness"]}`; components only for an admin |
| `GET /actuator/health/liveness`  | public | liveness probe — status only                                                      |
| `GET /actuator/health/readiness` | public | readiness probe — status only                                                     |
| `GET /actuator/metrics`          | ADMIN  | names of every meter                                                              |
| `GET /actuator/metrics/{name}`   | ADMIN  | one meter: measurements and tags, optional `?tag=key:value` filter                |
| `GET /actuator/info`             | ADMIN  | `app.*` from config, `build.*` from `build-info.properties`, JVM and OS           |

Anonymous callers get `401 UNAUTHORIZED` on `metrics`/`info`, a customer gets
`403 ACCESS_DENIED` — both `problem+json` like the rest of the API. `/actuator/env` and
`/actuator/beans` are not mapped (`404`): `management.endpoints.web.exposure.include` lists
only `health,info,metrics`, so nothing becomes reachable by accident.

```bash
curl localhost:8080/actuator/health                              # {"status":"UP","groups":["liveness","readiness"]}
curl localhost:8080/actuator/metrics -H "Authorization: Bearer $ADMIN_TOKEN"
curl localhost:8080/actuator/metrics/jvm.memory.used -H "Authorization: Bearer $ADMIN_TOKEN"
curl 'localhost:8080/actuator/metrics/ticketing.reservations?tag=outcome:created' \
  -H "Authorization: Bearer $ADMIN_TOKEN"
```

Next to the meters Boot instruments automatically (`http.server.requests`, `jvm.*`,
`hikaricp.*`, `system.*`) the service counts booking outcomes: **`ticketing.reservations`**
with an `outcome` tag — `created`, `replayed`, `seats_unavailable`, `invalid_state`,
`expired`. All five series exist at zero from startup, so a scrape never has to guess.
Counters only: nothing on this path queries the database, which is why there are no gauges.

The actuator endpoints are infrastructure and are deliberately not part of the OpenAPI
description.

## Seed users

Created on startup by `SeedUsersRunner` (idempotent; disable with `app.seed.enabled=false`).

| Email                       | Password         | Role      |
| --------------------------- | ---------------- | --------- |
| `admin@ticketing.local`     | `Admin1234!`     | ADMIN     |
| `organizer@ticketing.local` | `Organizer1234!` | ORGANIZER |
| `customer@ticketing.local`  | `Customer1234!`  | CUSTOMER  |

## API

Where the endpoints sit, who may call them, and how the resources chain together:

```mermaid
flowchart TB
    subgraph anon["public — no token"]
        direction LR
        REG["POST /api/auth/register"]
        LOGIN["POST /api/auth/login"]
        REF["POST /api/auth/refresh"]
        DISC["GET /api/events/public"]
        DET["GET /api/events/{id}"]
        SEATS["GET /api/events/{id}/seats"]
    end

    LOGIN -->|"accessToken (15 min)"| BEARER{{Bearer token}}
    REF -->|"new access token"| BEARER

    subgraph users["Users — any authenticated caller"]
        direction LR
        ME["GET /api/users/me"]
        USER["GET /api/users/{id}<br/>self or ADMIN"]
    end

    subgraph events["Events — ORGANIZER/ADMIN, owner or ADMIN"]
        direction LR
        CREATE["POST /api/events"]
        UPDATE["PUT /api/events/{id}"]
        PUBLISH["POST /api/events/{id}/publish"]
        LIST["GET /api/events"]
    end

    subgraph booking["Reservations — any authenticated user unless noted"]
        direction LR
        HOLD["POST /api/events/{id}/reservations<br/>Idempotency-Key required"]
        RES["GET /api/reservations/{id}<br/>holder or ADMIN"]
        CONFIRM["POST /api/reservations/{id}/confirm<br/>holder or ADMIN"]
        CANCEL["POST /api/reservations/{id}/cancel<br/>holder, event owner or ADMIN"]
        RESLIST["GET /api/events/{id}/reservations<br/>event owner or ADMIN"]
    end

    BEARER --> users
    BEARER --> events
    BEARER --> booking
    CREATE --> UPDATE --> PUBLISH
    PUBLISH -->|"published event"| HOLD
    PUBLISH --> DET
    PUBLISH --> DISC
    PUBLISH --> SEATS
    PUBLISH --> RESLIST
    HOLD --> CONFIRM
    HOLD --> RES
    HOLD --> CANCEL
```

Conventions that hold for every endpoint:

- Failures are RFC 9457 `application/problem+json` with a stable `code` field — see
  [Errors](#errors).
- `201` responses carry a `Location` header pointing at the created resource.
- Paged endpoints return `{content, page, size, totalElements, totalPages}` and take `page`,
  `size` (default 20, max 100) and `sort`; an unsupported sort property is a `400`.
- Timestamps are ISO-8601 instants in UTC.
- Booking is idempotent: `POST /api/events/{id}/reservations` requires `Idempotency-Key` and
  books seat numbers, e.g. `{"seatNumbers": ["A1", "A7"]}`.

### Authentication & users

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

### Authentication flow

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

### Events

| Method | Path                       | Auth              | Description                                                                      |
| ------ | -------------------------- | ----------------- | -------------------------------------------------------------------------------- |
| POST   | `/api/events`              | ORGANIZER / ADMIN | Create a draft event. `201` + `Location: /api/events/{id}`                       |
| PUT    | `/api/events/{id}`         | owner or ADMIN    | Replace content — in place if unpublished, into a **pending draft** if published |
| POST   | `/api/events/{id}/publish` | owner or ADMIN    | Publish the event, or apply its pending draft                                    |
| GET    | `/api/events`              | ORGANIZER / ADMIN | Management list: organiser sees own events, ADMIN sees all                       |
| GET    | `/api/events/{id}`         | public            | Uniform detail; unpublished → 404 unless owner/ADMIN                             |
| GET    | `/api/events/{id}/seats`   | public            | Seat map: every seat with `AVAILABLE` / `HELD` / `CONFIRMED`; optional `?row=A`  |
| GET    | `/api/events/public`       | public            | Published discovery: `from`, `to`, `q`                                           |

Every event response carries the `seatMap` it sells from (`{rows, seatsPerRow}`), its
`capacity` (`rows × seatsPerRow`) and `seatsAvailable` (`capacity` − the seats currently held
in `reservation_seats`), including the public detail and discovery endpoints.

**Seat map configuration.** `app.reservations.seat-map` defines the grid an event gets when
its request does not describe one: rows `A..G` with 30 seats each (210 seats). An event
copies the grid at creation, so changing the configuration later only affects new events. A
request may override it: `"seatMap": {"rows": ["A", "B"], "seatsPerRow": 10}` → 20
seats (`capacity` is no longer accepted in a request). On `PUT`, an omitted `seatMap` keeps
the event's current grid — the one exception to "PUT is a full replacement", because
defaulting it would silently resize the seat map.

| Endpoint                     | anon                | CUSTOMER | ORGANIZER (owner) | ORGANIZER (other)   | ADMIN |
| ---------------------------- | ------------------- | -------- | ----------------- | ------------------- | ----- |
| `POST /api/events`           | 401                 | 403      | 201               | 201                 | 201   |
| `PUT /api/events/{id}`       | 401                 | 403      | 200               | 403                 | 200   |
| `POST .../publish`           | 401                 | 403      | 200               | 403                 | 200   |
| `GET /api/events`            | 401                 | 403      | own only          | own only            | all   |
| `GET /api/events/{id}`       | 200 published / 404 | same     | 200               | 200 published / 404 | 200   |
| `GET /api/events/{id}/seats` | 200 published / 404 | same     | 200               | 200 published / 404 | 200   |
| `GET /api/events/public`     | 200                 | 200      | 200               | 200                 | 200   |

Management list filters: `ownerId` (ADMIN only — an ORGANIZER passing someone else's id gets
403), `published`, `q`, `from`, `to`. `from`/`to` are an inclusive window on `startsAt`
(ISO-8601 instants). Paging: `page`, `size` (default 20, max 100), `sort` whitelist
`startsAt | capacity | title | createdAt | updatedAt | publishedAt`. Public discovery
returns the same envelope with `EventResponse` items and always restricts to published events.

Event states and the endpoints that move between them:

```mermaid
stateDiagram-v2
    direction LR
    state "unpublished draft" as Draft
    state "published" as Published
    state "published with a pending draft" as Revision
    [*] --> Draft: POST /api/events
    Draft --> Draft: PUT /api/events/{id}
    Draft --> Published: POST /api/events/{id}/publish
    Published --> Revision: PUT /api/events/{id}
    Revision --> Revision: PUT /api/events/{id}
    Revision --> Published: POST /api/events/{id}/publish
```

### Event lifecycle and draft revisions

```bash
# create a draft (owner = authenticated organiser). Omitting seatMap uses the configured
# default grid (rows A-G, 30 seats per row = 210 seats); here it is overridden explicitly.
curl -X POST localhost:8080/api/events -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"title":"Jazz Night","venue":"Blue Hall","startsAt":"2027-01-10T19:00:00Z","endsAt":"2027-01-10T22:00:00Z","seatMap":{"rows":["A","B"],"seatsPerRow":50}}'

# publish: the event becomes readable by anyone
curl -X POST localhost:8080/api/events/$ID/publish -H "Authorization: Bearer $TOKEN"

# edit a published event: the live row is untouched, a pending draft is created
curl -X PUT localhost:8080/api/events/$ID -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"title":"Jazz Night (revised)","venue":"New Hall","startsAt":"2027-01-10T19:00:00Z","endsAt":"2027-01-10T22:00:00Z","seatMap":{"rows":["A","B","C"],"seatsPerRow":50}}'

# publish again: the draft replaces the live content and is removed
curl -X POST localhost:8080/api/events/$ID/publish -H "Authorization: Bearer $TOKEN"
```

- **Published content is immutable to the public.** `PUT` on a published event writes a single
  pending draft (`pendingDraft` in management responses); `GET /api/events/{id}` and
  `/api/events/public` keep serving the live content until the owner publishes again.
  Repeated `PUT`s update the same draft. Publishing with no pending draft →
  `409 EVENT_ALREADY_PUBLISHED`.
- **One response shape per endpoint.** `GET /api/events/{id}` returns `EventResponse` to
  everybody; `POST`/`PUT`/publish/management list return `ManagedEventResponse` (live fields +
  nullable `pendingDraft`), which only owner/admin endpoints can reach.
- **Optimistic locking.** `Event.version` (and the draft's own `version`) rejects concurrent
  writes with `409 CONCURRENT_MODIFICATION`; concurrent publishes of one event have exactly
  one winner. Publish also rejects an event whose `startsAt` has passed
  (`400 INVALID_REQUEST`).
- **Publishing never strands a seat.** If a draft's seat map no longer contains a seat that a
  `PENDING` or `CONFIRMED` reservation holds, publishing is refused with
  `409 SEAT_LAYOUT_CONFLICT` naming the seats; growing the grid is always fine. The check runs
  under the same event row lock as publish.
- **Timestamps.** `createdAt`, `updatedAt` move with live-row changes; `publishedAt` is when
  the currently live content was published. Draft edits do not touch them.

### Reservations

| Method | Path                             | Auth                       | Description                                                       |
| ------ | -------------------------------- | -------------------------- | ----------------------------------------------------------------- |
| POST   | `/api/events/{id}/reservations`  | any authenticated user     | Hold seat numbers. Requires `Idempotency-Key`. `201` + `Location` |
| GET    | `/api/reservations/{id}`         | holder, ADMIN              | Reservation detail                                                |
| POST   | `/api/reservations/{id}/confirm` | holder, ADMIN              | `PENDING → CONFIRMED`                                             |
| POST   | `/api/reservations/{id}/cancel`  | holder, event owner, ADMIN | `PENDING → CANCELLED`, releases the seats                         |
| GET    | `/api/events/{id}/reservations`  | event owner, ADMIN         | List for an event, optional `status` filter                       |

| Endpoint                             | anon | CUSTOMER (holder) | CUSTOMER (other) | ORGANIZER (owner) | ORGANIZER (other) | ADMIN |
| ------------------------------------ | ---- | ----------------- | ---------------- | ----------------- | ----------------- | ----- |
| `POST /api/events/{id}/reservations` | 401  | 201               | 201              | 201               | 201               | 201   |
| `GET /api/reservations/{id}`         | 401  | 200               | 403              | 403               | 403               | 200   |
| `POST .../confirm`                   | 401  | 200               | 403              | 403               | 403               | 200   |
| `POST .../cancel`                    | 401  | 200               | 403              | 200               | 403               | 200   |
| `GET /api/events/{id}/reservations`  | 401  | 403               | 403              | 200               | 403               | 200   |

The event's organizer can list and cancel its reservations but **cannot confirm** them:
confirmation belongs to the seat holder (or an admin).

Reservation states and the transitions between them — anything else is
`409 RESERVATION_INVALID_STATE`:

```mermaid
stateDiagram-v2
    direction LR
    [*] --> PENDING: POST /api/events/{id}/reservations
    PENDING --> CONFIRMED: confirm by the holder or an ADMIN, before expiresAt
    PENDING --> CANCELLED: cancel by holder / event owner / ADMIN, or the expiry sweep
    CONFIRMED --> [*]
    CANCELLED --> [*]
```

Booking lifecycle:

```bash
# 1. hold seat numbers (Idempotency-Key is mandatory; a 201 returns the reservation)
curl -i -X POST localhost:8080/api/events/$EVENT_ID/reservations \
  -H "Authorization: Bearer $TOKEN" -H 'Idempotency-Key: 6f2f2ad3-booking-1' \
  -H 'Content-Type: application/json' -d '{"seatNumbers":["A1","A2"]}'

# 2. retry the same call (network hiccup, double click): same reservation, no second hold
#    HTTP/1.1 201 … the stored body, Idempotency-Replayed: true, Cache-Control: no-store
#    (a replay carries no Location header — the original 201 did)
curl -i -X POST localhost:8080/api/events/$EVENT_ID/reservations \
  -H "Authorization: Bearer $TOKEN" -H 'Idempotency-Key: 6f2f2ad3-booking-1' \
  -H 'Content-Type: application/json' -d '{"seatNumbers":["A1","A2"]}'

# 3. confirm as the holder (an admin may confirm for them), cancel as holder or organizer
curl -X POST localhost:8080/api/reservations/$RESERVATION_ID/confirm -H "Authorization: Bearer $TOKEN"
curl -X POST localhost:8080/api/reservations/$RESERVATION_ID/cancel  -H "Authorization: Bearer $TOKEN"

# 4. the organizer's view of an event's reservations
curl "localhost:8080/api/events/$EVENT_ID/reservations?status=PENDING" -H "Authorization: Bearer $ORGANIZER_TOKEN"
```

- **No oversell.** A seat is held exactly while a row exists in `reservation_seats`, guarded
  by `UNIQUE (event_id, seat_no)`: a racing booking of the same seat violates the constraint,
  rolls back completely and gets `409 SEAT_UNAVAILABLE` with `unavailableSeats` naming the
  seat. The check is all-or-nothing: booking `A1,A2` when `A2` is taken holds nothing.
- **Holds expire.** A `PENDING` reservation holds its seats for
  `app.reservations.pending-ttl` (default 15m). Overdue holds are cancelled and released by a
  scheduled sweep (`app.reservations.expiry-sweep-interval`) and can no longer be confirmed
  (`409 RESERVATION_EXPIRED`) even before the sweep runs. Releasing a seat deletes its row,
  so it is bookable again immediately.
- **Idempotent booking.** `POST /api/events/{id}/reservations` requires `Idempotency-Key`
  (`400 IDEMPOTENCY_KEY_REQUIRED`). The key is scoped to `(user, method + path)` and lives
  `app.idempotency.ttl` (default 24h). A retry with the same body replays the original
  response with `Idempotency-Replayed: true`; the same key with a different seat list is
  `409 IDEMPOTENCY_KEY_REUSED`. Failed requests (e.g. `SEAT_UNAVAILABLE`) release the key, so
  they can be retried.
- **Seat validation.** The list must hold 1 to `app.reservations.max-seats-per-reservation`
  (default 5) seats, with no duplicates; every label must exist in the event's grid. Anything
  else is `400 INVALID_REQUEST`; an empty list is `400 VALIDATION_FAILED`. Labels are trimmed
  and upper cased, so `a1` and `A1` are the same seat.
- **Contention is explicit.** A `PENDING` reservation moves to `CONFIRMED` or `CANCELLED`
  once; a second attempt sees `409 RESERVATION_INVALID_STATE`.

### Seat map

```bash
curl localhost:8080/api/events/$EVENT_ID/seats
curl "localhost:8080/api/events/$EVENT_ID/seats?row=B"
```

```json
{
  "rows": ["A", "B"],
  "seatsPerRow": 2,
  "capacity": 4,
  "seatsAvailable": 2,
  "seats": [
    { "seatNo": "A1", "row": "A", "number": 1, "status": "CONFIRMED" },
    { "seatNo": "A2", "row": "A", "number": 2, "status": "AVAILABLE" },
    { "seatNo": "B1", "row": "B", "number": 1, "status": "AVAILABLE" },
    { "seatNo": "B2", "row": "B", "number": 2, "status": "HELD" }
  ]
}
```

`AVAILABLE`, `HELD` (a `PENDING` reservation) and `CONFIRMED` are the only states; who holds
a seat is never exposed. Visibility follows the event detail: unpublished events answer `404`
unless you own them or are an ADMIN. `?row=A` narrows the listing to one row while the totals
still describe the whole event.

## Data model

Flyway owns the schema (`src/main/resources/db/migration`, V1–V8); Hibernate maps it and
validates the mapping at startup (`ddl-auto: validate`).

```mermaid
erDiagram
    users ||--o{ user_roles : "has"
    users ||--o{ refresh_tokens : "owns"
    users ||--o{ events : "owns"
    users ||--o{ reservations : "books"
    events ||--o| event_drafts : "pending revision"
    events ||--o{ reservations : "booked by"
    events ||--o{ reservation_seats : "grid seats"
    reservations ||--o{ reservation_seats : "holds"
    users |o..o{ audit_logs : "actor (logical, no FK)"
    users |o..o{ idempotency_keys : "scope (logical, no FK)"

    users {
        uuid id PK
        varchar email UK
        varchar password_hash
        timestamptz created_at
        timestamptz last_login_at "nullable"
    }
    user_roles {
        uuid user_id PK
        varchar role PK
    }
    refresh_tokens {
        uuid id PK
        uuid user_id FK
        varchar token_hash UK
        uuid family_id
        timestamptz expires_at
        timestamptz revoked_at "nullable"
        varchar replaced_by_hash "nullable"
    }
    events {
        uuid id PK
        uuid owner_id FK
        varchar title
        varchar venue
        timestamptz starts_at
        timestamptz ends_at
        int capacity
        varchar seat_rows "canonical CSV, e.g. A,B,C"
        int seats_per_row
        boolean published
        bigint version
        timestamptz published_at "nullable"
    }
    event_drafts {
        uuid id PK
        uuid event_id FK
        varchar title
        varchar venue
        timestamptz starts_at
        timestamptz ends_at
        int capacity
        varchar seat_rows
        int seats_per_row
        bigint version
    }
    reservations {
        uuid id PK
        uuid event_id FK
        uuid user_id FK
        varchar status "PENDING | CONFIRMED | CANCELLED"
        int seats
        timestamptz expires_at
    }
    reservation_seats {
        uuid id PK
        uuid reservation_id FK
        uuid event_id FK
        varchar seat_no "UNIQUE (event_id, seat_no)"
    }
    idempotency_keys {
        uuid id PK
        uuid user_id
        varchar idempotency_key
        varchar endpoint
        varchar request_hash
        varchar response_hash "nullable"
        int response_status "nullable"
        varchar status "IN_PROGRESS | COMPLETED"
        timestamptz ttl
    }
    audit_logs {
        uuid id PK
        uuid actor_id "nullable, no FK"
        varchar action
        varchar resource_type
        varchar resource_id
        varchar ip
        varchar user_agent
        timestamptz created_at
    }
```

- `reservation_seats` is the seat ledger: a seat is held exactly while its row exists, and
  `UNIQUE (event_id, seat_no)` is the whole no-oversell guarantee. `event_id` is repeated on
  the row so the constraint scopes to the event; the same index serves the seat-map query.
- `events.capacity` is derived (`rows × seats_per_row`) and stored so list sorting and the
  response shape stay simple; `CHECK (seats_per_row >= 1 AND capacity >= 1)` guards the grid.
  The same two columns plus the same CHECK live on `event_drafts`, so a pending revision
  carries the grid it would switch the event to.
- `event_drafts.event_id` is unique: an event has at most one pending revision, and a row
  exists only while an edit of a published event has not been published yet.
- `reservations` enforces `seats > 0` (the number of `reservation_seats` rows, denormalised so
  paging and sorting do not need the join); after insert, `status` is the only column that
  changes.
- `idempotency_keys` is unique per `(user_id, endpoint, idempotency_key)` and bounded by `ttl`.
- `audit_logs.actor_id` and `idempotency_keys.user_id` are logical references without a foreign
  key: audit rows outlive deleted users and idempotency rows expire on their own.
- Indexes follow the queries: `events (owner_id, updated_at)` for the management list,
  `events (published, starts_at)` for discovery, `reservations (event_id, status)` for the
  per-event list, `reservations (status, expires_at)` for the expiry sweep,
  `reservation_seats (event_id, seat_no)` for both booking and the seat map, and
  `idempotency_keys (ttl)` for key expiry.
- **Migration V8** upgrades an existing database in place: events and drafts become one row
  `A` of their old `capacity`, `events.reserved_seats` is dropped, and each PENDING/CONFIRMED
  reservation is expanded into `A1..An` labels in creation order.

## Architecture

```mermaid
flowchart LR
    client["Client"] --> limiter["RateLimitFilter<br/>token bucket per method + route + client"]
    limiter --> auth["JWT authentication<br/>plus URL/method rules"]
    auth --> controller["@RestController<br/>request DTO validation"]
    controller --> service["@Service · @Transactional<br/>business rules, ownership checks, state changes"]
    service --> repository["Spring Data repositories"]
    repository --> db[("H2<br/>schema owned by Flyway")]
    service -.->|"REQUIRES_NEW · fail-open"| audit["AuditService"]
    audit -.-> db
    scheduler["@Scheduled<br/>reservation expiry · rate-limit bucket sweep"] --> service
```

- **Layering.** Controller → service → repository/domain. Entities never leave the service
  layer, DTOs are records, and `ClientRequestContext` keeps servlet types out of services so
  the rules stay unit-testable.
- **Authorization in two places.** Role gates (`@PreAuthorize`) where no row is needed, and
  ownership checks inside the services where it is — they throw `AccessDeniedException`, which
  the security chain renders as `403 ACCESS_DENIED`.
- **Rate limiting first.** The limiter runs before any credential or signature work, keyed by
  `(method, route, client address)`.
- **Errors.** Every domain failure is an `ApiException` carrying an `ErrorCode`; a single
  `GlobalExceptionHandler` renders them as RFC 9457 `application/problem+json`, and anything
  unexpected becomes a sanitised `500 INTERNAL_ERROR`.
- **Transactions.** One per request. A booking inserts its `reservation_seats` rows in the
  same transaction as the reservation, so a seat conflict rolls the whole attempt back; the
  status transitions remain conditional `UPDATE`s, so they need no retry loop either. Events
  and drafts carry `@Version` for content edits.
- **Scheduled work.** Overdue `PENDING` reservations are released every
  `app.reservations.expiry-sweep-interval`; idle rate-limit buckets are dropped every
  `app.security.rate-limit.sweep-interval`.
- **Audit.** Written in its own short transaction (`REQUIRES_NEW`) and fail-open: a failed
  audit write logs a warning and never fails the request.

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

`code` is the stable contract; the `type` URI is derived from it
(`https://api.ticketing.example/problems/<kebab-code>`), so a code can never drift from its
status or title. `401` responses also carry `WWW-Authenticate: Bearer`.

Validation failures carry an `errors` array of `{field, message}`:

```json
{
  "type": "https://api.ticketing.example/problems/validation-failed",
  "title": "Request validation failed",
  "status": 400,
  "detail": "Request validation failed",
  "instance": "/api/events",
  "code": "VALIDATION_FAILED",
  "errors": [{ "field": "title", "message": "must not be blank" }]
}
```

Full catalogue:

| Status | `code`                                                       | Raised when                                                                                                                                                                                                                                                    |
| ------ | ------------------------------------------------------------ | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 400    | `VALIDATION_FAILED`                                          | Bean Validation on the request body fails (`errors[]` present)                                                                                                                                                                                                 |
| 400    | `INVALID_REQUEST`                                            | Cross-field or business rule: `endsAt` before `startsAt`, `startsAt` in the past, unsupported sort property, publishing after the start time, an invalid seat map, a seat label outside the grid, a duplicated seat, more seats than the per-reservation limit |
| 400    | `IDEMPOTENCY_KEY_REQUIRED`                                   | Booking called without an `Idempotency-Key` header                                                                                                                                                                                                             |
| 401    | `UNAUTHORIZED`                                               | Missing, expired or invalid access token                                                                                                                                                                                                                       |
| 401    | `INVALID_CREDENTIALS`                                        | Login failed — same answer for unknown email and wrong password                                                                                                                                                                                                |
| 401    | `INVALID_REFRESH_TOKEN`                                      | Unknown, expired or revoked refresh token                                                                                                                                                                                                                      |
| 403    | `ACCESS_DENIED`                                              | Role or ownership check failed                                                                                                                                                                                                                                 |
| 404    | `USER_NOT_FOUND`, `EVENT_NOT_FOUND`, `RESERVATION_NOT_FOUND` | Unknown id — also used when the caller may not learn that the resource exists                                                                                                                                                                                  |
| 409    | `EMAIL_ALREADY_REGISTERED`                                   | Register with an email that is already taken                                                                                                                                                                                                                   |
| 409    | `EVENT_ALREADY_PUBLISHED`                                    | Publish an already published event that has no pending draft                                                                                                                                                                                                   |
| 409    | `CONCURRENT_MODIFICATION`                                    | Optimistic lock clash on an event or draft; re-read and retry                                                                                                                                                                                                  |
| 409    | `EVENT_NOT_PUBLISHED`                                        | The owner tries to book their own unpublished event (customers get 404)                                                                                                                                                                                        |
| 409    | `EVENT_ALREADY_STARTED`                                      | Booking an event whose `startsAt` has passed                                                                                                                                                                                                                   |
| 409    | `SEAT_UNAVAILABLE`                                           | A requested seat is already held; the problem carries `unavailableSeats`                                                                                                                                                                                       |
| 409    | `SEAT_LAYOUT_CONFLICT`                                       | Publishing a seat map that no longer contains a held seat                                                                                                                                                                                                      |
| 409    | `RESERVATION_EXPIRED`                                        | A confirm arrived after `expiresAt`                                                                                                                                                                                                                            |
| 409    | `RESERVATION_INVALID_STATE`                                  | Transition not allowed from the current state                                                                                                                                                                                                                  |
| 409    | `IDEMPOTENCY_KEY_REUSED`                                     | Same key, different request body                                                                                                                                                                                                                               |
| 409    | `IDEMPOTENCY_IN_PROGRESS`                                    | A duplicate with the same key has not committed yet                                                                                                                                                                                                            |
| 429    | `RATE_LIMIT_EXCEEDED`                                        | Bucket empty; the response carries `Retry-After`                                                                                                                                                                                                               |
| 500    | `INTERNAL_ERROR`                                             | Unexpected failure — generic detail, stack trace only in the log                                                                                                                                                                                               |

## Rate limiting and audit

| Route                             | Burst | Refill      |
| --------------------------------- | ----- | ----------- |
| `POST /api/auth/login`            | 5     | 5 / minute  |
| `POST /api/auth/register`         | 3     | 3 / hour    |
| `POST /api/auth/refresh`          | 10    | 10 / minute |
| `POST /api/events`                | 30    | 30 / minute |
| `GET /api/events/public`          | 60    | 60 / minute |
| `POST /api/events/*/reservations` | 20    | 20 / minute |

Token bucket per `(method, route, client address)`, in-memory (no extra dependencies, no
Redis). Rules may name an HTTP method, so the creation limit does not throttle
`GET /api/events`; rule paths are Spring `PathPattern`s, so
`POST /api/events/*/reservations` matches any event id. Over the limit → `429`,
`Retry-After: <seconds>`, `code: RATE_LIMIT_EXCEEDED`; the request is logged at WARN and
leaves no audit row. The limiter can be switched off with
`app.security.rate-limit.enabled=false`.

Audited events: `USER_REGISTERED`, `LOGIN_SUCCEEDED`, `LOGIN_FAILED` (actor `null`),
`TOKEN_REFRESHED`, `REFRESH_TOKEN_REUSE_DETECTED`, `EVENT_CREATED`, `EVENT_UPDATED`,
`EVENT_PUBLISHED`, `RESERVATION_CREATED`, `RESERVATION_CONFIRMED`, `RESERVATION_CANCELLED`,
`RESERVATION_EXPIRED` (actor `null`, written by the expiry sweep). The write happens in its own
transaction and is fail-open; it never stores passwords, tokens or event content.

## Configuration

| Property                                                            | Default                                                | Notes                                                       |
| ------------------------------------------------------------------- | ------------------------------------------------------ | ----------------------------------------------------------- |
| `app.security.jwt.secret`                                           | dev-only default                                       | base64, ≥32 bytes, override with `JWT_SECRET`               |
| `app.security.jwt.issuer` / `audience`                              | `https://api.ticketing.example` / `ticketing-api`      | both validated on every token                               |
| `app.security.jwt.access-ttl`                                       | `15m`                                                  | access token lifetime                                       |
| `app.security.jwt.refresh-ttl`                                      | `7d`                                                   | refresh token lifetime                                      |
| `app.security.jwt.clock-skew`                                       | `30s`                                                  | leeway when validating `exp`/`nbf`                          |
| `app.security.rate-limit.enabled`                                   | `true`                                                 | `false` switches the limiter off                            |
| `app.security.rate-limit.rules.*`                                   | see above                                              | per-route `method`, `path`, `capacity`, `period`            |
| `app.security.rate-limit.max-keys`                                  | `10000`                                                | memory bound for the bucket map                             |
| `app.security.rate-limit.sweep-interval`                            | `PT1M`                                                 | how often idle buckets are dropped                          |
| `app.reservations.pending-ttl`                                      | `15m`                                                  | how long a hold keeps its seats                             |
| `app.reservations.expiry-sweep-interval`                            | `PT1M`                                                 | delay between expiry sweeps                                 |
| `app.reservations.max-seats-per-reservation`                        | `5`                                                    | how many seats one reservation may hold                     |
| `app.reservations.seat-map.rows`                                    | `[A, B, C, D, E, F, G]`                                | default row labels (1-4 letters, unique); events copy them  |
| `app.reservations.seat-map.seats-per-row`                           | `30`                                                   | default seats per row (1-1000); default grid = 7 × 30 = 210 |
| `app.idempotency.ttl`                                               | `24h`                                                  | how long a used `Idempotency-Key` stays bound               |
| `app.seed.enabled`                                                  | `true`                                                 | seed the accounts in [Seed users](#seed-users) on startup   |
| `spring.datasource.url`                                             | `jdbc:h2:file:./data/ticketing;DB_CLOSE_ON_EXIT=FALSE` | local file database                                         |
| `spring.jpa.hibernate.ddl-auto`                                     | `validate`                                             | Flyway owns the schema                                      |
| `spring.data.web.pageable.max-page-size`                            | `100`                                                  | upper bound for `size` on paged endpoints                   |
| `springdoc.api-docs.enabled` / `springdoc.swagger-ui.enabled`       | `true`                                                 | set both to `false` to hide the docs                        |
| `springdoc.swagger-ui.try-it-out-enabled` / `persist-authorization` | `true`                                                 | UI defaults                                                 |
| `management.endpoints.web.exposure.include`                         | `health,info,metrics`                                  | what is mapped under `/actuator`                            |
| `management.endpoint.health.show-details` / `show-components`       | `when-authorized`                                      | health breakdown only for the authorities in `roles`        |
| `management.endpoint.health.roles`                                  | `ROLE_ADMIN`                                           | authority that may see health details                       |
| `management.endpoint.health.probes.enabled`                         | `true`                                                 | adds the liveness and readiness probe endpoints             |
| `server.shutdown`                                                   | `graceful`                                             | drains in-flight requests, closes the H2 file cleanly       |

Defaults live in `src/main/resources/application.yaml`; every property can be overridden by
environment variable or command line (`--app.reservations.pending-ttl=5m`).

## Tests

211 tests: Mockito unit tests for the service rules, MockMvc integration tests against an
in-memory H2, and concurrency tests that drive the real server over HTTP. Classes ending in
`Test` are plain unit tests; `*IT` classes are Spring Boot tests and share
`support/AbstractApiIT` (database reset, user fixtures, token helper).

| Class                       | Kind                       | Covers                                                                                       |
| --------------------------- | -------------------------- | -------------------------------------------------------------------------------------------- |
| `TicketingApplicationTests` | smoke                      | application context starts and the migrations apply                                          |
| `JwtServiceTest`            | unit                       | claims, expiry, tampered signature, wrong key/audience, weak secret                          |
| `RefreshTokenServiceTest`   | unit (Mockito)             | hashing, rotation, reuse → family revoke, expiry, rotation race                              |
| `RateLimiterTest`           | unit                       | burst, continuous refill, per-key isolation, sweep, `max-keys`                               |
| `AuthServiceTest`           | unit (Mockito)             | duplicate email, ADMIN self-assign, uniform login failure, audit calls                       |
| `AuthFlowIT`                | integration (H2 + MockMvc) | full flow, ProblemDetail shapes, rotation/reuse, audit content                               |
| `RoleAccessIT`              | security                   | self-or-ADMIN rule: 200 / 403 / 401 cases                                                    |
| `RateLimitIT`               | integration                | 429 + `Retry-After` after the burst                                                          |
| `EventServiceTest`          | unit (Mockito)             | ownership 403/404, draft rules, default/overridden seat map, publish layout guard            |
| `EventFlowIT`               | integration (H2 + MockMvc) | lifecycle incl. draft round trip, error shapes, paging, audit trail                          |
| `EventDiscoveryIT`          | integration                | published-only, window, `q` on title/venue, literal wildcards, paging                        |
| `EventSecurityIT`           | security                   | full role matrix and draft visibility                                                        |
| `EventConcurrencyIT`        | concurrency (real HTTP)    | publish race = one winner; concurrent `PUT` → 200/409, never a 5xx                           |
| `ReservationServiceTest`    | unit (Mockito)             | seat-list validation, conflicts, unique-constraint race, state machine, authorization, sweep |
| `IdempotencyServiceTest`    | unit (Mockito)             | fingerprinting, key scope, replay, reuse detection, duplicate race                           |
| `ReservationFlowIT`         | integration (H2 + MockMvc) | book seats → replay → confirm → cancel, conflicts, expiry, seat map, layout guard on publish |
| `ReservationSecurityIT`     | security                   | role matrix for booking, reading, confirming, cancelling, listing                            |
| `ReservationConcurrencyIT`  | concurrency (real HTTP)    | same seat → one winner, distinct seats, overlapping requests, same-key duplicates, races     |
| `OpenApiDocsIT`             | integration                | docs and UI are public, every path documented, header schema, styles inlined, API protected  |
| `ActuatorIT`                | integration                | public probes, admin-only metrics/info, health details, exposure list, booking counters      |
| `TicketingMetricsTest`      | unit                       | counter registration at zero, `outcome` tags, per-outcome accumulation                       |
| `SeatMapTest`               | unit                       | label generation/parsing, grid validation, `A2` before `A10` ordering                        |
| `ReservationPropertiesTest` | unit                       | default grid A-G × 30 = 210, normalisation, invalid configuration fails at startup           |

## Project layout

```
src/main/java/com/example/ticketing
├── config/      SecurityConfig, JwtConfig, JwtProperties, ClockConfig, ReservationProperties,
│                IdempotencyProperties, OpenApiConfig, SwaggerUiStyleConfig, SeedUsersRunner
├── controller/  AuthController, UserController, EventController, ReservationController
├── service/     AuthService, JwtService, RefreshTokenService, AppUserDetailsService,
│                EventService, ReservationService, ReservationBookingService, IdempotencyService
├── repository/  UserRepository, RefreshTokenRepository, AuditLogRepository, EventRepository,
│                EventDraftRepository, ReservationRepository, ReservationSeatRepository,
│                IdempotencyKeyRepository
│   └── impl/    EventSpecifications
├── domain/      User, RefreshToken, AuditLog, Event, EventDraft, Reservation, ReservationSeat,
│                IdempotencyKey
├── enums/       Role, AuditAction, ReservationStatus, IdempotencyStatus, SeatAvailability
├── seats/       SeatMap, SeatLabels
├── dto/         request/response records, SeatMapRequest/View/Response, SeatView,
│                ClientRequestContext, PageResponse
├── exception/   ErrorCode, ApiException hierarchy, SeatUnavailableException,
│                GlobalExceptionHandler, ProblemDetailWriter
├── security/    ProblemDetail entry point and access denied handler, ActorContext
├── ratelimit/   RateLimiter, RateLimitFilter, RateLimitProperties
├── audit/       AuditService
└── metrics/     TicketingMetrics, ReservationOutcome
src/main/resources/db/migration   V1__auth_schema.sql … V8__numbered_seats.sql
src/main/resources/swagger-ui     custom.css (inlined into the Swagger UI page)
src/test/java/com/example/ticketing  *Test (unit), *IT (integration/security/concurrency/docs),
                                  support/AbstractApiIT
docs/adr                          0001–0006, the reasoning behind the design decisions
Dockerfile, docker-compose.yml, .dockerignore   image build, local stack, build-context filter
```

## Design decisions

The non-obvious choices, and why they were made. The full reasoning lives in the ADRs.

| Area                    | Decision                                                                                                                                                                                                                      | Why                                                                                                                                                                                    |
| ----------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **Authentication**      | HS256 access tokens (15 min) plus opaque refresh tokens (7 days) stored only as SHA-256 hashes, rotated on every use; replaying a rotated token revokes the whole family; failures answer a uniform `401 INVALID_CREDENTIALS` | request auth stays stateless while refresh stays revocable — a JWT cannot be taken back, an opaque token can; a uniform login failure prevents user enumeration                        |
| **Passwords**           | BCrypt, cost 12                                                                                                                                                                                                               | adaptive cost, no reversible storage                                                                                                                                                   |
| **Persistence**         | Flyway owns the schema, Hibernate validates the mappings; H2 file DB locally                                                                                                                                                  | schema changes are reviewable SQL, and a mapping mismatch fails at startup instead of altering tables                                                                                  |
| **Errors**              | RFC 9457 `application/problem+json` with a stable `code`; the `type` URI is derived from the code                                                                                                                             | one shape for every failure — including 401/403 from the filter chain and 429 from the limiter — with a machine-readable contract next to the human text                               |
| **Rate limiting**       | In-memory token bucket per `(method, route, client address)`; rules are configuration with a method and a `PathPattern`                                                                                                       | protects credential and discovery endpoints without Redis; a new rule needs no code                                                                                                    |
| **Audit trail**         | Append-only `audit_logs`, written in a `REQUIRES_NEW` transaction, fail-open, identifiers only                                                                                                                                | failures worth investigating are recorded even when the business call fails, and auditing never becomes a second point of failure or a secret leak                                     |
| **Published content**   | Editing a published event writes one `event_drafts` row; only `publish` changes what the public sees                                                                                                                          | customers book against content that cannot shift under them; repeated edits update the same draft                                                                                      |
| **Content concurrency** | `@Version` optimistic locking on events and drafts, plus a pessimistic row lock on `publish`                                                                                                                                  | rare conflicts surface as `409 CONCURRENT_MODIFICATION` instead of lost updates, and the publish layout check cannot race another publish                                              |
| **Seat map**            | Rectangular grid (`rows × seatsPerRow`) configured under `app.reservations.seat-map` (default `A..G` × 30), copied per event and overridable per request                                                                      | one configuration like the seat limit, an event keeps the grid it was created with, and requiring `PUT` to keep an omitted grid avoids silently resizing seats                         |
| **Seat accounting**     | `reservation_seats` rows, `UNIQUE (event_id, seat_no)`; held = row exists, released = row deleted after a won transition                                                                                                      | the constraint, not arithmetic in Java, makes a second booking of the same seat impossible; all-or-nothing rollback keeps partial holds out of the table                               |
| **Reservation state**   | Compare-and-set conditional updates on `status`; no `@Version` on `reservations`                                                                                                                                              | exactly one caller wins a transition, so seats are released exactly once — a version column would give the loser a generic retryable conflict instead of "already confirmed/cancelled" |
| **Holds**               | `PENDING` holds expire after `app.reservations.pending-ttl`; the scheduled sweep and a request-time check both enforce it                                                                                                     | an abandoned booking must not lock capacity, and confirming an overdue hold must fail even before the sweep runs                                                                       |
| **Idempotency**         | The `Idempotency-Key` row is written inside the booking transaction and completed with the response; replays are answered from the stored row                                                                                 | at most one reservation per key, a replay returns the original result byte-for-byte, and a failed attempt releases the key so it can be retried                                        |
| **API docs**            | springdoc generates OpenAPI 3.1 from the controllers, with per-operation security requirements and a small inlined stylesheet                                                                                                 | the docs cannot drift from the code, and public endpoints are not documented as requiring a token                                                                                      |
| **Observability**       | Health probes are public and status-only; `info` and `metrics` sit behind `ROLE_ADMIN`; booking outcomes are one `ticketing.reservations` counter tagged with `outcome`                                                       | a container can probe without a credential, metrics are never public, and scraping never opens a transaction — counters only, no gauges                                                |
| **Packaging**           | Two-stage Dockerfile (JDK build stage → alpine JRE, non-root user), configuration through environment variables, H2 in a named volume, graceful shutdown                                                                      | the image builds with nothing but Docker and stays environment-agnostic, and `docker stop` closes the database file cleanly                                                            |

Further reading:

- [ADR 0001 — authentication design and persistence](docs/adr/0001-auth-and-persistence.md)
- [ADR 0002 — rate limiting and audit trail](docs/adr/0002-rate-limit-and-audit.md)
- [ADR 0003 — event model, draft revisions and authorization](docs/adr/0003-event-model-and-authorization.md)
- [ADR 0004 — reservations: no oversell, holds and idempotent booking](docs/adr/0004-reservations-and-idempotency.md)
- [ADR 0005 — observability and packaging](docs/adr/0005-observability-and-packaging.md)
- [ADR 0006 — seats by number from a configurable seat map](docs/adr/0006-seat-number-reservations.md)

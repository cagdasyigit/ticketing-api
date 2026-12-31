# ADR 0004 — Reservations: no oversell, holds and idempotent booking

Status: Accepted. **Seat allocation is superseded by [ADR 0006](0006-seat-number-reservations.md)**
(seats are booked by number from a seat grid, enforced by a unique constraint on
`reservation_seats` instead of the `reserved_seats` counter described in section 1). The hold
lifecycle, the strict state machine, the expiry sweep and the idempotency design below still
apply unchanged.

## Context

A reservation takes seats away from a shared pool (`events.capacity`) and later either
confirms or releases them. Two failure modes matter more than anything else here:

- **Oversell** — two customers, or the same customer twice, booking the last seats.
- **Duplicate holds** — a client retrying a booking after a timeout (or a double click) that
  holds two sets of seats for one intent.

Both have to hold under concurrency and under retries, and both must be observable in tests.

## Decisions

### 1. A counter on the event, claimed with one conditional UPDATE

`events.reserved_seats` (migration V5) holds the seats taken by PENDING and CONFIRMED
reservations. It is changed **only** by two statements on `EventRepository`:

```sql
update events set reserved_seats = reserved_seats + :seats
 where id = :eventId and published = true and reserved_seats + :seats <= capacity;

update events set reserved_seats = reserved_seats - :seats
 where id = :eventId and reserved_seats >= :seats;
```

The capacity predicate is evaluated under the row's write lock, so the claim either takes the
seats or reports 0 rows; there is no read-then-write window. A DB CHECK
(`reserved_seats >= 0 and reserved_seats <= capacity`) is the backstop that turns a logic bug
into a constraint violation instead of silent corruption.

- **Why not `SELECT ... FOR UPDATE` then check in Java**: it works, but it serialises every
  booking on the event and still needs the same conditional update for safety when two
  transactions both passed the Java check on different snapshots. One statement is simpler to
  reason about and to test.
- **Why not derive the count** (`select sum(seats) from reservations where status in (...)`):
  it turns every booking into an aggregate over the reservation table and offers no atomic
  place to enforce `sum <= capacity`.
- `reserved_seats` is mapped `insertable = false, updatable = false`: JPA never writes it, so
  an event content edit (`applyDraft`, which replaces `capacity`) cannot overwrite the counter
  with a stale value.
- Availability is derived, not stored: `Event.seatsAvailable() = capacity - reservedSeats`,
  and both event response DTOs expose it as `seatsAvailable`.

### 2. Event capacity can never drop below what is already reserved

Publishing a revision whose capacity is lower than the seats held by existing reservations is
rejected with 409 `EVENT_CAPACITY_BELOW_RESERVATIONS`, and the published event is left
untouched (the draft stays pending). `EventService.publish` loads the event with
`findByIdForUpdate` (`PESSIMISTIC_WRITE`) so the check cannot race a concurrent seat claim.

### 3. Reservation lifecycle and compare-and-set transitions

`reservations` (migration V6): `id`, `event_id`, `user_id`, `status`, `seats`, `created_at`,
`expires_at`. States: `PENDING → CONFIRMED` and `PENDING → CANCELLED`, both terminal.

Every transition is a single conditional UPDATE keyed on the current status:

- `confirmIfPending(id, PENDING, CONFIRMED, now)` — also requires `expires_at > now`;
- `cancelIfPending(id, PENDING, CANCELLED)`;
- `cancelIfExpired(id, PENDING, CANCELLED, now)` — used by the sweep.

The affected-row count decides the winner, so `reservation` deliberately carries **no
`@Version`**: with `@Version` a concurrent loser would surface as
`CONCURRENT_MODIFICATION`, which is less accurate than "already confirmed" / "already
cancelled", and the seat release would still have to be guarded separately. Seats are
released only by the caller that won `PENDING → CANCELLED`, so they go back exactly once —
verified over real HTTP by `ReservationConcurrencyIT` (concurrent cancels, and a cancel
racing the expiry sweep).

`GET`/list remain plain reads; nothing there can violate an invariant.

### 4. Holds expire, and expiry is also a request-time concern

A hold lasts `app.reservations.pending-ttl` (default 15m). A scheduled sweep
(`app.reservations.expiry-sweep-interval`, default 1m) cancels overdue PENDING rows, releases
their seats and writes a `RESERVATION_EXPIRED` audit row (actor `null`: the system did it).
Because the sweep and a client cancel share the same conditional update, whichever runs
second is a no-op.

Expiry is checked at use time too: confirming an overdue hold fails with 409
`RESERVATION_EXPIRED` even if the sweep has not run yet, so capacity is never blocked by a
hold that is no longer valid.

### 5. Booking is idempotent through a `Idempotency-Key` header

`POST /api/events/{id}/reservations` requires the header (missing → 400
`IDEMPOTENCY_KEY_REQUIRED`, > 255 chars → 400). `idempotency_keys` (migration V7) stores one
row per `(user_id, endpoint, idempotency_key)` — `endpoint` is `"POST " + requestURI`, so the
same key on two different events is two different scopes. The row holds the request hash, the
recorded status and body (COMPLETED) and a TTL (`app.idempotency.ttl`, default 24h).

The orchestration is deliberate about transaction boundaries (`ReservationBookingService`,
_not_ transactional):

1. `ReservationService.createPending` runs in one transaction: insert the key row
   (IN_PROGRESS) → claim seats → insert the reservation → audit → mark the key COMPLETED with
   the serialised 201 body.
2. A concurrent duplicate loses on `UNIQUE (user_id, endpoint, idempotency_key)`; the
   `DataIntegrityViolationException` becomes `DuplicateIdempotencyKeyException`, the
   transaction rolls back, and the orchestrator calls `IdempotencyService.replay(...)` in a
   fresh read-only transaction:
   - same request hash → the recorded status and body, returned with
     `Idempotency-Replayed: true` (and `Cache-Control: no-store`);
   - different request hash → 409 `IDEMPOTENCY_KEY_REUSED`;
   - no row / still IN_PROGRESS → 409 `IDEMPOTENCY_IN_PROGRESS` (the winner has not committed
     yet).

Because the key row lives in the business transaction, **failed requests release their key**:
a 409 `INSUFFICIENT_SEATS` or a validation failure leaves nothing behind, so the client may
retry the same key. Only successful responses are replayed, and the stored response is
replayed verbatim (same id, same `expiresAt`), so a retry is indistinguishable from the
original for the client.

- **Why not a filter/servlet-level cache**: the decision needs the authenticated user and the
  request body, and the recorded response must be written in the same transaction as the
  business effect. Doing it in the service layer keeps the "at most once" property tied to the
  seat claim.
- **Why store the response body** instead of recomputing it: after the fact the reservation
  may have been confirmed or cancelled; a retry must see what the original call returned.

### 6. Authorization: the holder confirms, holder or organizer cancels

The event's organizer can see and release bookings on their own event but does **not** confirm
them: confirmation belongs to the person holding the seats (or an admin acting for them).

| Operation                             | Holder (CUSTOMER) | Event's organizer | Other organizer | ADMIN | Anonymous |
| ------------------------------------- | ----------------- | ----------------- | --------------- | ----- | --------- |
| `POST /api/events/{id}/reservations`  | ✅                | ✅                | ✅              | ✅    | 401       |
| `GET /api/reservations/{id}`          | ✅                | 403               | 403             | ✅    | 401       |
| `POST /api/reservations/{id}/confirm` | ✅                | 403               | 403             | ✅    | 401       |
| `POST /api/reservations/{id}/cancel`  | ✅                | ✅                | 403             | ✅    | 401       |
| `GET /api/events/{id}/reservations`   | 403               | ✅                | 403             | ✅    | 401       |

Any authenticated user may hold seats (organizers included). Cancellation is allowed for the
holder, the event's organizer and admins, since releasing seats is always safe. Ownership
checks happen in the service (they need the entity), and failures throw Spring Security's
`AccessDeniedException` so the existing handler renders 403.

Booking an unpublished event is a 404 `EVENT_NOT_FOUND` for customers (the endpoint must not
confirm the event exists) and 409 `EVENT_NOT_PUBLISHED` for the owner/admin. Booking an event
that has already started is 409 `EVENT_ALREADY_STARTED`.

### 7. Business limit on seats per reservation

`app.reservations.max-seats-per-reservation` (default **5**) is configuration, not a schema
constant: `seats > max` is 400 `INVALID_REQUEST` (`seats must be between 1 and 5`), while
`seats < 1` is caught earlier by Bean Validation (`@Min(1)`, 400 `VALIDATION_FAILED` with an
`errors` array). Keeping the number in configuration lets the business change it without a
migration, and the two failure modes stay distinguishable.

### 8. Rate limiting and audit

- New rate-limit rule `reservation-create`: `POST /api/events/*/reservations`, 20/min. Rule
  paths are now matched as Spring `PathPattern`s (parsed once and cached per rule), because a
  booking URL carries the event id.
- Audit actions `RESERVATION_CREATED`, `RESERVATION_CONFIRMED`, `RESERVATION_CANCELLED`,
  `RESERVATION_EXPIRED` with `resourceType = "RESERVATION"` and the reservation id.
- Error codes added: `IDEMPOTENCY_KEY_REQUIRED` (400), `IDEMPOTENCY_KEY_REUSED`,
  `IDEMPOTENCY_IN_PROGRESS`, `EVENT_NOT_PUBLISHED`, `EVENT_ALREADY_STARTED`,
  `INSUFFICIENT_SEATS`, `RESERVATION_INVALID_STATE`, `RESERVATION_EXPIRED`,
  `EVENT_CAPACITY_BELOW_RESERVATIONS` (409), `RESERVATION_NOT_FOUND` (404).

### 9. Testing notes

- Unit tests cover the service rules with mocked repositories (`ReservationServiceTest`,
  `IdempotencyServiceTest`); `ReservationFlowIT` walks the HTTP lifecycle including replay,
  expiry (an overdue hold is backdated with `JdbcTemplate`) and the capacity guard on publish.
- `ReservationConcurrencyIT` uses the real server (random port, blocking `RestClient`, threads
  released by a gate): 24 threads × 1 seat against capacity 10 → exactly 10 × 201 and 14 × 409;
  8 threads with the same `Idempotency-Key` → one reservation row and one id; 4 concurrent
  confirms → one 200; 4 concurrent cancels → one 200 and seats released once.
- The test profile raises Hikari's pool (a booking holds one connection while the
  `REQUIRES_NEW` audit write checks out a second) and sets `LOCK_TIMEOUT 20000` per
  connection: H2 gives up on a contended row after about a second, which would otherwise turn
  a legitimate seat-claim queue into a 500.

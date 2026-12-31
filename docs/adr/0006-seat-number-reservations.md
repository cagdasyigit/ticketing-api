# ADR 0006 — Seats by number from a configurable seat map

Status: Accepted (supersedes the seat-allocation part of ADR 0004)

## Context

ADR 0004 reserved an anonymous _number_ of seats: the event carried a `capacity` and a
`reserved_seats` counter, and a booking asked for `{"seats": 2}`. That keeps the competitive
checks trivially atomic (one conditional UPDATE) but it cannot express what a real ticket
buyer does: pick specific seats. This branch replaces the counter with numbered seats and
keeps the rest of the design — holds, the strict state machine, the expiry sweep, idempotent
booking — exactly as it was.

Two forces shape the decision:

- **The grid** has to be something an operator can configure once and that an event can
  override, like the per-reservation seat limit.
- **Atomicity** must keep working without serialising bookings, and a seat that is held must
  be impossible to hold twice.

## Decision: a rectangular seat grid, configured and copied per event

- `app.reservations.seat-map.rows` (labels, default `A..G`) and
  `app.reservations.seat-map.seats-per-row` (default 30) define the **default grid**: 7 × 30 =
  210 seats, `A1` .. `G30`. `ReservationProperties` validates the grid at startup (labels
  1-4 letters, unique, at most 100 rows, 1-1000 seats per row) and refuses to start on a
  broken configuration.
- An event **copies** the grid it is created with (`events.seat_rows`, `events.seats_per_row`),
  so changing the configuration later affects new events only. `capacity` stays a stored
  column — the product of the two — so sorting and the response shape do not change.
- `POST`/`PUT /api/events` accept an optional `seatMap: {rows, seatsPerRow}` to override the
  default per event. `PUT` without `seatMap` keeps the event's current grid: defaulting it
  would silently resize the seat map on every content edit, the one documented exception to
  "PUT is a full replacement".
- Labels are `<ROW><number>`; row labels are letters only, so the label parses unambiguously.
  Input is trimmed and upper cased before validation.
- **Why a grid and not an `event_seats` inventory table.** A grid needs no per-seat rows, no
  bulk insert on event creation and no bookkeeping when a draft changes; existence of a seat
  is arithmetic. It costs the ability to model irregular layouts (aisles, vip blocks) — the
  inventory table is the natural next step if that is ever needed.

## Decision: a unique constraint replaces the counter

`reservation_seats (id, reservation_id, event_id, seat_no)` with
`UNIQUE (event_id, seat_no)`:

- **Claiming** = inserting one row per requested seat in the same transaction as the
  reservation. A second booking of the same seat violates the constraint, the whole
  transaction rolls back (all-or-nothing) and the caller gets `409 SEAT_UNAVAILABLE`.
- **Releasing** = deleting the rows, only after the status transition was won
  (`cancelIfPending` / `cancelIfExpired`), so a cancel racing the sweep frees the seat once.
- `event_id` is repeated on the row so the uniqueness scope is the event; the same index
  serves the seat-map query.
- A pre-check (`findTaken`) lists the colliding seats for the common case, which is what the
  `unavailableSeats` array in the problem detail comes from. A request that passes the
  pre-check and still loses the insert race is handled in `ReservationBookingService`, after
  the rollback, with a fresh read that names the seats that won.
- `seatsAvailable` is `capacity − count(reservation_seats)`, computed with one count per
  event and one batched count per page.
- **Why not keep a counter**: a counter has to be derived from seat rows on every change and
  can drift. With row-per-seat ownership the invariant is the constraint, not arithmetic in
  Java, and the database enforces it under every interleaving.
- **Trade-off**: a booking now writes N rows instead of one `UPDATE`; the maximum is the
  configured per-reservation limit (default 5).

## Decision: publishing may shrink the grid only if no held seat disappears

The layout lives in the draft like any other content. Publishing a draft whose grid no longer
contains a seat that a PENDING or CONFIRMED reservation holds would strand that reservation,
so `publish` reads the held seat labels under the existing event row lock and refuses with
`409 SEAT_LAYOUT_CONFLICT` naming the seats. Growing the grid, or renaming an unused row, is
always fine.

_Known limit_: a booking that read the old grid before a shrinking publish committed can still
insert a seat label that the new grid does not contain; the next publish will report it. The
window is bounded by the booking transaction, and closing it completely would mean locking the
event row on every booking — the serialisation ADR 0004 deliberately avoided.

## API

| Endpoint                             | Change                                                                                                                                                                           |
| ------------------------------------ | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `POST /api/events/{id}/reservations` | body `{"seatNumbers": ["A1","A7"]}`; `400 INVALID_REQUEST` for duplicates, labels outside the grid, or more seats than the limit; `409 SEAT_UNAVAILABLE` with `unavailableSeats` |
| `GET /api/events/{id}/seats`         | new, public (same visibility as the event detail); every seat with `AVAILABLE` / `HELD` / `CONFIRMED`, optional `?row=A`, totals for the whole event                             |
| event responses                      | `seatMap {rows, seatsPerRow}` next to the derived `capacity` and `seatsAvailable`; `capacity` is gone from the request                                                           |
| reservation responses                | `seatNumbers` next to the `seats` count                                                                                                                                          |
| `POST`/`PUT /api/events`             | optional `seatMap`; `capacity` is no longer accepted                                                                                                                             |

`ErrorCode`: `INSUFFICIENT_SEATS` and `EVENT_CAPACITY_BELOW_RESERVATIONS` are replaced by
`SEAT_UNAVAILABLE` and `SEAT_LAYOUT_CONFLICT`. The `ticketing.reservations` metric keeps its
shape; the outcome tag `insufficient_seats` is now `seats_unavailable`.

## Migration (V8)

Existing data is preserved rather than dropped:

1. `events` and `event_drafts` get `seat_rows` + `seats_per_row`; existing rows become one row
   `A` with `seats_per_row = capacity`, so every event keeps its capacity.
2. `events.reserved_seats` and its CHECK are dropped.
3. `reservation_seats` is created with the unique constraint.
4. PENDING and CONFIRMED reservations are expanded into seat labels `A1..An`, allocated in
   creation order per event with a window `SUM(seats)` offset and a recursive CTE. CANCELLED
   reservations get no seats, exactly as their seats were already free.

Verified on the development database: after the migration the old events report
`seatMap {rows: ["A"], seatsPerRow: <old capacity>}` and the old reservations appear as
`CONFIRMED` seats in the seat map.

## Consequences

- Bookings address seats by name; overselling is structurally impossible rather than guarded
  by an arithmetic check.
- A client needs the seat map (or the event's `seatMap` grid) to choose seats; the free/held
  view is one public request.
- Grids are capped at 100 rows × 1000 seats (100 000 seats); the seat-map endpoint returns
  the whole grid by default and `?row=` narrows it.
- `reservations.seats` stays as a denormalised count so paging, sorting and the response
  shape are unchanged.
- Sections, prices and irregular rows would need a materialised seat table; the grid is the
  simplest model that still demonstrates the concurrency mechanics.

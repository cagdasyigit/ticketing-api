# ADR 0003 — Event model, draft revisions and authorization

Status: Accepted (Phase 2)

## Context

Organisers create and publish events; customers discover published ones. Unlike auth, events
introduce a public/private boundary on the _same_ resource and a lifecycle where content is
visible to third parties once published — editing it in place would silently change what
customers booked against.

## Decisions

### 1. Live content on `events`, pending revision in `event_drafts`

- `events` carries exactly the case study's fields (`id`, `owner_id`, `title`, `venue`,
  `starts_at`, `ends_at`, `capacity`, `published`, `version`) plus `created_at`,
  `updated_at`, `published_at`.
- `event_drafts` holds **at most one** pending revision per event (`event_id` is UNIQUE). It
  has its own `version` optimistic lock and timestamps, and no JPA association to `Event`
  (plain `eventId` UUID) so it can be loaded and deleted independently.
- Branch table:

  | State                    | `PUT /api/events/{id}`      | `POST .../publish`                                |
  | ------------------------ | --------------------------- | ------------------------------------------------- |
  | never published          | edits the live row in place | `Event.publish(now)`                              |
  | published, no draft      | creates the single draft    | 409 `EVENT_ALREADY_PUBLISHED`                     |
  | published, draft present | updates the draft in place  | validate, `Event.applyDraft(draft)`, delete draft |

- **Why not full revision history** (`event_revisions` with DRAFT/PUBLISHED/SUPERSEDED and a
  pointer on `events`): it keeps history we do not need, moves `title`/`venue`/… out of the
  `Event` entity the case study lists, and forces every public query through a join. The
  single-draft model keeps public reads on one indexed table (`published, starts_at`).
- **Why not extra columns on `events`** (`draft_title`, …): nullability everywhere, no
  per-draft version for optimistic locking, and the row reads badly.
- No discard endpoint: a stray draft is overwritten by the next `PUT` or applied by publish.
- Drafts can only exist for published events, so the management list batch-loads drafts with
  `findByEventIdIn` only for the published ids on the page (one query, skipped entirely when
  the page has no published events).

### 2. Publishing is the only way public content changes

`publish` validates `startsAt > now`, then either flips `published` or copies the draft into
the live row, sets `published_at = now` and removes the draft. `published_at` therefore means
"when the currently live content was published" and is refreshed on each publish.

`updated_at` moves on live-row mutations only; editing a pending draft does not touch it,
because nothing the public sees has changed.

### 3. Optimistic locking instead of last-write-wins

`@Version` on both `Event` and `EventDraft`. Consequences, all verified by
`EventConcurrencyIT` over real HTTP:

- concurrent publishes of the same event → exactly one 200, the rest 409 (either
  `EVENT_ALREADY_PUBLISHED` or `CONCURRENT_MODIFICATION`);
- concurrent edits of an existing draft → 200 or 409, never a 5xx, still exactly one draft;
- two requests creating the _first_ draft race on the `UNIQUE (event_id)` constraint; the
  loser's `DataIntegrityViolationException` is translated to 409 `CONCURRENT_MODIFICATION`
  (via `saveAndFlush` inside the service) instead of escaping as a 500 at commit time.

`ObjectOptimisticLockingFailureException` maps to 409 `CONCURRENT_MODIFICATION` in the global
exception handler; the client re-reads and retries.

The service flushes before mapping responses (`saveAndFlush`) so the returned `version` and
timestamps are the persisted ones, not pre-flush values.

### 4. Authorization: role gate on the controller, ownership check in the service

- Role gate: `@PreAuthorize("hasAnyRole('ORGANIZER','ADMIN')")` on create and the management
  list — no entity needed.
- Ownership ("owner or ADMIN") needs the entity. Checking it in the service instead of a SpEL
  bean avoids loading the event twice and gives the right ordering: missing → 404
  `EVENT_NOT_FOUND`, foreign event → 403 `ACCESS_DENIED`. Failures throw Spring Security's
  `AccessDeniedException`, so the existing handler chain already renders the 403 ProblemDetail.
- **The management list is scoped, not filtered**: an ORGANIZER is always restricted to their
  own `ownerId`; passing someone else's id is a 403, not an empty list. ADMIN may pass any
  `ownerId` or none.
- **`GET /api/events/{id}` returns one uniform body to everybody** (`EventResponse`).
  Availability is the authorization: published → anyone; unpublished → owner/admin (200),
  everyone else 404 `EVENT_NOT_FOUND` so the endpoint does not confirm a draft exists.
  The pending draft never appears here — only on owner/admin endpoints
  (`ManagedEventResponse`), which is uniform for their audience because those endpoints are
  role-gated.
- Public discovery (`GET /api/events/public`) is anonymous and always adds
  `published = true`; a draft revision does not change the published result until applied.

### 5. Validation

- Bean Validation on the request: `title`/`venue` not blank and ≤ 200, `startsAt`/`endsAt` not
  null, `capacity` 1..100000.
- Cross-field / business rules in `EventService` and the entity: `endsAt > startsAt`,
  `startsAt` in the future on create, `startsAt > now` on publish. Cross-field failures are
  400 `INVALID_REQUEST` with a prose `detail` (a stable per-rule code was not worth the
  catalogue growth); bean-validation failures stay 400 `VALIDATION_FAILED` with the `errors`
  array. DB CHECK constraints (`capacity > 0`, `ends_at > starts_at`) back the same rules.
- `from`/`to` on search are the discovery window applied to `startsAt` (inclusive), accepted
  as ISO-8601 instants only; `from > to` is rejected with 400.

### 6. Paging, sorting, search

- Responses use `PageResponse<T>(content, page, size, totalElements, totalPages)` instead of
  serialising Spring Data's `Page`; default size 20, `spring.data.web.pageable.max-page-size` 100.
- Sort whitelist `{startsAt, capacity, title, createdAt, updatedAt, publishedAt}`; anything
  else is 400 (prevents sorting by arbitrary entity paths). Management default
  `updatedAt desc`, public default `startsAt asc`.
- `q` matches title OR venue case-insensitively, with `%`, `_` and `\` escaped so user input
  is literal (a query of `%` must not match everything).

### 7. Rate limiting and audit

- Rate limit rules gained an optional HTTP method; `ruleFor(method, path)` and the bucket key
  includes the method, so `POST /api/events` (30/min) does not throttle `GET /api/events`.
  `GET /api/events/public` is limited at 60/min because it is anonymous.
- `AuditAction` gained `EVENT_CREATED`, `EVENT_UPDATED`, `EVENT_PUBLISHED` with
  `resourceType = "EVENT"` and the event id as resource id.

# Adding a feature

A checklist for one feature that goes all the way through, say "users can rate a video 1-5". Work
on a branch (see "Contributing" in the [README](../README.md#contributing)) and do the steps in
this order, since each layer builds on the one below.

## 1. Database

- [ ] Add a `CREATE TABLE IF NOT EXISTS video_ratings` section to
      `backend/src/main/resources/db/migration/R__schema.sql`, the only schema file. Write it so it's
      safe to run twice, and never add a new migration file ([database.md](database.md#migrations)).
- [ ] Reference `users (id)` with `ON DELETE CASCADE` so deleting an account removes the rows.
- [ ] Index every foreign key column that isn't the first column of another index (`SchemaTest`
      fails otherwise).
- [ ] Add `CHECK` constraints that repeat the backend's rules (`rating BETWEEN 1 AND 5`), and a
      primary key or unique index for "one per user".
- [ ] Rebuild (`docker compose up --build`) and look at the table in psql or pgAdmin.

## 2. Repository and its test

- [ ] Put the SQL in a `*Repository` class in the feature's package. Use `?` placeholders for every
      value, and filter every query on the user id passed in from the controller.
- [ ] If there's a per-user limit, count and insert inside `Database.inTransaction`, locking the
      user's row first (see `SavedVideoRepository.save`).
- [ ] Write `*RepositoryTest` against the real test database: only your own rows come back, the
      limit holds under parallel requests, the cascade and `CHECK`s work. Call
      `TestDatabase.reset()` in `@BeforeEach` ([testing.md](testing.md)).

## 3. Controller, API test and AccessControlTest

- [ ] Add a `*Controller` with a `register(RoutesConfig routes)` method, and call it in
      `App.main` next to the others.
- [ ] Get the user with `AuthController.currentUser(ctx)` and answer 401 when it's empty. Never
      take a user id from the request.
- [ ] Validate path params (video ids must match `[A-Za-z0-9_-]{11}`) and parse bodies with
      `RequestBodies.parse` into a record, so unknown fields are a 400.
- [ ] Throw `ApiException` for expected errors (`badRequest`, `notFound`, `conflict`). Use the same
      404 for "someone else's" and "doesn't exist".
- [ ] Give the endpoint a rate limit: a `RequestLimit` field (per IP, plus per account for
      signed-in writes), checked first thing in the handler. Pick a number well above what the
      frontend sends in a minute of heavy use and say why in a comment (see `FeedController`).
- [ ] If the endpoint stores an IP address, add its column to `IpRetention.clearOld` and
      `IpRetentionTest`, so it's cleared after 90 days.
- [ ] Write an API test with `ApiServer` for status codes and bad input (bad input is a 400, never
      a 500).
- [ ] Add every new `/api/me` or `/api/admin` route to `AccessControlTest`.

The CSRF check, security headers and body size cap come from `App.configure` automatically.

## 4. Frontend

- [ ] Add typed calls in `frontend/src/api/<feature>.ts`, all through `request()` from `client.ts`,
      with an `api/<feature>.test.ts`.
- [ ] Build the component in `src/components/` (or a page; see
      [frontend.md](frontend.md#adding-a-page)), with a `*.test.tsx` next to it that mocks the API
      module and covers loading, empty, error and guest states.
- [ ] Show anything that came from another user, YouTube or the LLM as React text only.
- [ ] Check it at phone width and in dark mode.
- [ ] If it uses a new outside domain (images, embeds), add that exact domain to the CSP in
      `frontend/vite.config.ts`.

## 5. Docs and security

- [ ] Add the endpoints to [api.md](api.md) and the tables to [database.md](database.md).
- [ ] Add the feature to "Features" in the README, and to `ProductPitch.tsx` once it ships.
- [ ] Add a row to the matching table in [SECURITY.md](../SECURITY.md) saying how the feature meets
      the requirement (and a Known gap if something isn't covered), and go through its "Checklist
      for new features".

## 6. Before the pull request

```powershell
docker compose run --rm backend-tests
docker compose exec frontend npm test
docker compose exec frontend npm run build
```

Then open the PR. CI runs the same checks plus CodeQL ([testing.md](testing.md#what-ci-runs)).

# Testing

Every new class or component should come with tests. All commands below work in PowerShell or Git
Bash from the repo root, with Docker Desktop running.

## Running tests

```powershell
docker compose run --rm backend-tests                                  # all backend tests (starts db if needed)
docker compose exec frontend npm test                                  # all frontend tests (app must be running)
docker compose exec frontend npm run build                             # type-check + production build
```

### One backend test

Pass your own Maven command to the test container. `clean` keeps a stale build from confusing
Flyway (see [database.md](database.md#migrations)):

```powershell
docker compose run --rm backend-tests mvn -B clean test -Dtest=FeedControllerTest
docker compose run --rm backend-tests mvn -B clean test -Dtest=FeedControllerTest#methodName
docker compose run --rm backend-tests mvn -B clean test "-Dtest=*RepositoryTest"
```

After editing `R__schema.sql`, the quick check is the three schema tests (safe to run twice, an old
database catching up, seeds moving in place; also every foreign key has an index and nothing blocks
deleting a user):

```powershell
docker compose run --rm backend-tests mvn -B clean test "-Dtest=SchemaTest,DatabaseMigrationTest,SeedUpgradeTest"
```

### One frontend test

```powershell
docker compose exec frontend npm test -- src/pages/FeedPage.test.tsx
docker compose exec frontend npm test -- src/pages/FeedPage.test.tsx -t "part of the test name"
```

Run frontend tests through Vitest (`npm test`), not `node`: Node can't run `.ts` or `.tsx` test
files and reports `Unknown file extension ".tsx"`.

### Two backend runs at once

Two runs (two people on one machine, or two branches in separate checkouts) would normally drop
each other's test database and overwrite each other's compiled classes in `backend/target`. Give
the second run its own database name and build folder:

```powershell
# PowerShell
$env:TEST_DB_NAME = 'brainfeed_test_b'
docker compose run --rm backend-tests mvn -B clean test "-Dbrainfeed.buildDir=target-b"
Remove-Item Env:TEST_DB_NAME
```

```bash
# Git Bash
TEST_DB_NAME=brainfeed_test_b docker compose run --rm backend-tests mvn -B clean test -Dbrainfeed.buildDir=target-b
```

`TEST_DB_NAME` must start with `brainfeed_test` and use only `a-z`, `0-9` and `_`. `target-*/`
folders are gitignored; delete them when you're done.

### Vulnerability scans

```powershell
docker compose run --rm backend-tests mvn -B verify -P security-scan   # Java libraries (OWASP Dependency-Check)
docker compose exec frontend npm run audit:security                    # npm packages
```

The Java scan needs a free `NVD_API_KEY` in `.env` (see `.env.example`) and fails on anything CVSS
7 or higher. The first run downloads the vulnerability database and takes a while. Checked false
positives go in `backend/dependency-check-suppressions.xml` with a reason and an expiry date. CI
also runs it weekly once the key is saved as a GitHub secret (see
["The weekly vulnerability scan"](#the-weekly-vulnerability-scan)).

## Backend tests

JUnit 6, in `backend/src/test/java`, in the same package as the class they test (for example
`feed/FeedControllerTest.java`). They never call YouTube or Ollama. There's no mocking library:
tests use small fakes instead (an `Llm` that returns a canned reply, a subclass that records
calls). There are three kinds:

| Kind | Use it for | How | Examples |
|---|---|---|---|
| Unit tests | Logic: parsing, validation, limits, prompt cleaning | Keep testable logic in small methods, or pass fakes into the constructor. For Javalin's `Context`, a `java.lang.reflect.Proxy` stand-in is enough | `FeedControllerTest`, `FeedRefresherTest`, `TopicReviewerTest`, `StudyParserTest`, `RequestBodiesTest` |
| Database tests | Anything the database decides: only your own rows coming back, limits under parallel requests, cascades, `CHECK`s | Real SQL against Postgres through `db/TestDatabase`. Call `TestDatabase.reset()` in `@BeforeEach` | `PlaylistRepositoryTest`, `SavedRepositoriesTest`, `AiTopicRepositoryTest` |
| API tests | Behavior over real HTTP: status codes, cookies, headers, CSRF, JSON rules | `ApiServer` sets up Javalin with `App.configure` exactly like production, plus the routes you add, and keeps cookies like a browser | `AuthApiTest`, `FeedApiTest`, `QuizApiTest`, `TopicFinderApiTest`, `WatchHistoryControllerTest` |

Every repository class gets a database test. See [database.md](database.md#test-databases) for how
the test database works and when database tests are skipped.

### The AccessControlTest rule

`AccessControlTest` wires every controller the way `App.java` does and checks that each `/api/me`
route answers 401 to guests, and each `/api/admin` route answers 403 to non-admins and to admins
without two-step verification. **When you add
an `/api/me` or `/api/admin` route, add it to the `USER_ROUTES` or `ADMIN_ROUTES` list there,** and
wire the new controller in its setup if it's a new one. It's the one place that catches a
forgotten login check.

In tests that need an admin, `TestDatabase.makeAdmin(id)` also turns two-step verification on, since
the admin routes require it; `makeAdminWithoutTwoStep(id)` sets only the flag, to test the refusal.

## Frontend tests

Vitest, next to the file they test (`FeedPage.tsx` → `FeedPage.test.tsx`).

- Component and page tests start with `// @vitest-environment jsdom` and use React Testing
  Library (`render`, `screen`, `fireEvent`).
- They mock the `src/api/` modules with `vi.mock`, so no backend is needed. The API modules'
  own tests stub `fetch` instead.
- `src/test/fakeIntersectionObserver.ts` lets a test pretend the user scrolled (infinite scroll,
  pausing off-screen videos).
- Cover what the user sees while loading, when a list is empty, and when a request fails.
- Anything from YouTube, the LLM or another user (titles, summaries, usernames) should have a test
  that it renders as plain text.
- `src/styles/contrast.test.ts` checks the theme colors in `index.css` against WCAG 2.2 AA in both
  themes (see "Colors and contrast" in [frontend.md](frontend.md#colors-and-contrast)). If it fails
  after a color change, pick a lighter or darker value rather than lowering the limit.

## Test data

Keep it plain: `test@sru.edu`, `testuser`, "Video abc", and so on. `TestDatabase.addUser("testuser")`
makes `testuser@sru.edu`.

## What CI runs

`.github/workflows/ci.yml` runs on every push to `main` and every pull request:

| Job | What it does |
|---|---|
| `backend` | `mvn -B verify` on Java 25 with a throwaway Postgres 18, so all three kinds of backend tests run (`REQUIRE_DB_TESTS=true`, so database tests can't be skipped) |
| `docker` | Builds the backend image and validates `docker-compose.yml` |
| `frontend` | `npm ci`, `npm audit --audit-level=high`, `npm test`, `npm run build` on Node 24 |
| `codeql` | CodeQL `security-extended` analysis for Java and TypeScript |

Dependabot opens weekly update PRs (see "Dependency updates" in the README), and CI runs on those
too.

### The weekly vulnerability scan

`.github/workflows/security-scan.yml` runs the Java scan (`mvn -B verify -P security-scan`, tests
skipped) every Monday at 06:17 UTC, and whenever someone starts it from the repo's **Actions** tab
(**Security scan**, then **Run workflow**). It fails on anything CVSS 7 or higher, like the scan run
by hand; the failing run's log names each library and CVE. New CVEs are published against libraries
we already use, which is why it runs on a schedule and not only on pushes.

It needs the NVD API key as a repository secret. Without one the scan is skipped (the run passes
with a note saying so), so it never fails on a fork or a fresh copy. To add it (repo admins only):

1. Get a free key at https://nvd.nist.gov/developers/request-an-api-key (it arrives by email).
2. On GitHub, open the repo's **Settings**, then **Secrets and variables**, then **Actions**.
3. Click **New repository secret**, name it `NVD_API_KEY`, paste the key and save.
4. On the **Actions** tab, run **Security scan** once to check it works. The first run downloads
   the whole NVD database (often 15 minutes or more); the data is cached with the Maven files, so later
   runs only download what changed since.

Only the scan step gets the key, and the workflow's token can only read the repo.

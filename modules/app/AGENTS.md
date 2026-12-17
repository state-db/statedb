# modules/app agent guide

## Test database and transactions

- Every `@QuarkusTest` that reads or writes domain tables extends
  `app.statedb.app.DatabaseTest` and declares `@QuarkusTest` directly on the
  concrete test class so Quarkus ArC registers it as a test bean.
- `DatabaseTest`'s `@AfterEach` delegates to `TestDb.reset()`, which commits a
  wipe of test-owned tables while preserving startup-seeded
  `service_secrets_keyset`, reloads `PolicySetCache` when policy grants were
  removed, and resets `InMemoryGitHubAppManager`. Do not write per-test
  `@AfterEach` SQL cleanups or duplicate token-hashing helpers.
- Use `db.seed*` outside active transactions for committed fixtures (HTTP
  requests, `requiringNew()` services, and concurrent tests). Use
  `@TestTransaction` for single-transaction rollback tests when nothing under
  test opens its own transaction.
- Use `QuarkusTransaction.requiringNew()` directly for mid-test committed
  mutations, worker threads, and fresh-session entity reads (`findById`, `find`)
  after HTTP or `requiringNew()` writes. Unwrapped reads on the test thread are
  safe only for scalar `count()`, projections, and native `SELECT`s.
- Use `Races.holdThenContend` for deterministic PostgreSQL lock-wait races
  instead of `Thread.sleep` barriers.

## Test speed and structure

- Keep `modules/app` on the single default Quarkus test boot. Do not add
  `@TestProfile` subclasses just to vary a configuration property: override
  `@ApplicationScoped` beans per test class with
  `QuarkusMock.installMockForType(...)` (extracting a small `@ApplicationScoped`
  config bean such as `BootstrapOidcProviderName` when needed), or pass policies
  and configuration directly in pure JUnit tests.
- Add cases to existing domain suites instead of creating 1–2 test
  `@QuarkusTest` files. Prefer a single test using `assertAll` over
  `@ParameterizedTest` matrices that repeat `TestDb.reset()` across static
  endpoint or input tables.
- Keep `native-agent-trace` in `modules/app/pom.xml` scoped to non-`@QuarkusTest`
  unit tests (`CedarNativeAgentTraceTest`, `DatabaseCredentialsProviderTest`);
  never run Quarkus HTTP suites under the JVMTI agent. Keep
  `<statedb.skipDefaultTests>` defaulting to `${skipTests}` so `-DskipTests` in
  `Dockerfile.native` skips `default-test`.
- Avoid fixed `Thread.sleep` windows in concurrency tests; synchronize worker
  startup with latches and assert completed concurrent work within a generous
  ceiling. In embedded HTTP unit tests, share `HttpServer`/`HttpClient` across
  tests with `sun.net.httpserver.nodelay=true` and HTTP/1.1 to avoid Linux
  delayed-ACK stalls.

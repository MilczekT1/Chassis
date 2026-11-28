* [Upgrading Chassis](#upgrading-chassis)
* [Release process](#release-process)
* [Architecture rules (Corral)](#architecture-rules-corral)
* [Cross cutting concerns](#cross-cutting-concerns)
    * [Exception handling with problem details response](#exception-handling)
  * [Testing](#testing)
      * [@FixedClock](#fixedClock)
    * [LogbackVerifierExtension](#logbackVerifierExtension)
    * [ClearCollections](#clearCollections)
    * [ClearTables](#clearTables)
    * [WithMongo and WithPostgres](#withMongo-and-withPostgres)
  * [Logging](#logging)
  * [Observability](#observability)
* [Changelog:](#changelog)
    * [13.04.2025](#13042025)
        * [Dropped openapi parent support](#dropped-openapi-parent-support)
        * [Dependencies update](#dependencies-update)
        * [CI:](#ci)
    * [09.11.2024](#09112024)
        * [Major refactoring of modules](#major-refactoring-of-modules)
        * [Changed test execution and reporting](#changed-test-execution-and-reporting)
      * [CI:](#ci-1)
    * [28.01.2024:](#28012024)
    * [18.01.2024:](#18012024)
    * [08.06.2023:](#08062023)
    * [10.04.2023:](#10042023)
    * [08.04.2023:](#08042023)
    * [6.07.2022:](#6072022)
    * [15.12.2021:](#15122021)
    * [25.07.2021:](#25072021)
    * [31.07.2020:](#31072020)

### Upgrading Chassis

Run from the service's root, with `<version>` the Chassis release you are upgrading to:

```
./mvnw org.openrewrite.maven:rewrite-maven-plugin:6.46.1:run \
  -Drewrite.recipeArtifactCoordinates=io.github.milczekt1:chassis-rewrite:<version> \
  -Drewrite.activeRecipes=io.github.milczekt1.chassis.UpgradeChassis
```

Use `dryRun` in place of `run` to get a patch in `target/rewrite/rewrite.patch` to review, instead of changed files.
For an older `<version>`, take the plugin version from that release's README: each recipe is built for one.

It changes:

* the Chassis version: the `chassis-parent` parent, `io.github.milczekt1:chassis*` dependencies and BOM imports, and
  the property holding their version (e.g. `chassis.version`). It never lowers a version.
* what the releases up to `<version>` broke, only where the service needs it, e.g. declaring `testcontainers-mongodb`
  in modules whose tests use it.

It does not adopt new Chassis features (`@WithMongo`, `@WithPostgres`, `@ClearTables`, …), tidy what still works, or
apply Spring Boot's and Spring Cloud's own migrations.

The recipe artifact and the new Chassis POMs both come from GitHub Packages, so that repository must be visible from
the service's root, e.g. through `~/.m2/settings.xml`.

### Release process

Releases run in CI via the **Release** GitHub Actions workflow (manual `workflow_dispatch`
trigger). Only allowlisted users may trigger it.

1. Go to **Actions → Release → Run workflow**.
2. Enter:
    - **releaseVersion** — the version to release, e.g. `0.5.1` (no `-SNAPSHOT`).
    - **nextVersion** — the next development version, e.g. `0.5.2` (no `-SNAPSHOT`; the
      workflow appends it).
3. Run it. The workflow checks you are on the allowlist, creates branch `release/v<version>`,
   commits the release version (crediting you as co-author), commits the bump to
   `<nextVersion>-SNAPSHOT`, pushes the branch, then opens a PR (`release/v<version>` →
   `master`) and enables **auto-merge** (rebase). The PR merges automatically once the required
   checks pass.
4. The merge runs **Publish release** (`publish-release.yml`). It finds the
   `Release Chassis <version>` commit as it landed on `master`, verifies that tree, deploys all
   modules to GitHub Packages, tags it `v<version>` and creates the GitHub Release. To retry a
   failed run, dispatch **Publish release** from `master` with the version; every step is
   skipped when already done.

The trigger allowlist is hardcoded in `.github/workflows/release.yml` as
`RELEASE_ALLOWED_ACTORS` (space-separated GitHub usernames); edit it via a normal PR.

**One-time setup (maintainer):**

- Install a **GitHub App** on the repo with **Contents: write** and **Pull requests: write**,
  and store its credentials as repo secrets `RELEASE_APP_ID` and `RELEASE_APP_PRIVATE_KEY`.
  The release PR is created under this App so it triggers CI (a PR created by the default
  token would not, and auto-merge would hang).
- Enable **Settings → General → Allow auto-merge**.
- Keep the **build check required** on `master` branch protection — this is the gate
  auto-merge waits on.

Release PRs must be merged with **rebase**, never squash: **Publish release** needs the release
commit and the snapshot bump as two separate commits on `master`.

`publish-java.yml` ("Publish artifact (manual re-publish)") is a manual-only escape hatch that
deploys the checked-out ref; it does not bump or tag.

### Architecture rules (Corral)

Every module with code except `chassis-rules-internal` itself runs [Corral](https://github.com/MilczekT1/Corral)
catalog rules in its unit tests: `ChassisInternalArchitectureTests` wires `ChassisInternalArchitectureRules` from
`chassis-rules-internal`.
Violations that predate a rule are frozen as debt in the module's `src/test/resources/archunit/frozen`;
only new ones fail the build. Settings (`archunit.properties`, `corral.properties` with the property
prefix and any exclusions) live in each module's `src/test/resources`.

**Each module scans only its own classes.** The tests use
`@AnalyzeClasses(locations = CurrentModuleLocations.class)` (from Corral's SDK), which imports the `target/test-classes` and
`target/classes` of the module the test was compiled in. Do not switch to `packages = ...` with
`ImportOption.DoNotIncludeJars`: in this reactor, sibling modules are on the test classpath as
`target/classes` directories under `./mvnw test` and in IntelliJ, but as jars under `./mvnw verify`, so a
downstream module would scan its dependencies' classes in some runs and not others, and its freeze store
would change with the command.

**CI fails when the build changes a freeze store.** After `./mvnw clean install`, the `build` job runs
`git status --porcelain -- ':(glob)**/src/test/resources/archunit/frozen/**'` and fails if anything is
listed. The store changes when a new rule records its first entry or when frozen debt is fixed; run
`./mvnw test` locally and commit the store together with that change. This includes a Corral upgrade
that adds rules to a wired group. Keep the `:(glob)` form: a plain `'*/src/test/resources/archunit/frozen'`
pathspec matches no file, and the check would always pass.

### Cross cutting concerns

#### Exception handling

> [!IMPORTANT]
> Required property: \
> spring.mvc.problemdetails.enabled: false

Generic exceptions are provided. If they are thrown, application should return response compatible with
ProblemDetail [RFC 7807 standard](https://datatracker.ietf.org/doc/html/rfc7807).

Throw or extend those RuntimeExceptions:

| Exception                    | Response status |
|------------------------------|-----------------|
| BadRequestException          | 400             |
| ResourceCreationException    | 400             |
| ResourceNotFoundException    | 404             |
| ResourceConflictException    | 409             |
| InternalServerErrorException | 500             |

##### Problem details

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "Test message",
  "instance": "urn:trace:0af7651916cd43dd8448eb211c80319c",
  "timestamp": "2024-12-03T10:31:09.840944Z"
}
```

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "Constraint Violation",
  "instance": "urn:trace:4bf92f3577b34da6a3ce929d0e0e4736",
  "violations": [
    {
      "field": "age",
      "message": "must be greater than or equal to 18"
    }
  ],
  "timestamp": "2024-12-03T12:55:48.119636Z"
}
```

`instance` identifies the error occurrence: `urn:trace:<trace ID>` of the request's trace, set by
`chassis-starter-observability` when a trace is active and `chassis.observability.traces.exposeHeaders` is on (the
default). Otherwise it is absent. A handler that sets `instance` itself keeps its value.

#### Testing

###### FixedClock

You can use @FixedClock annotation to mock clock in tests. Example usage:

```java

@FixedClock
@TestToolsIntegrationTest
class FixedClockIT {

    @Autowired
    Clock clock;

    @Test
    void givenClassLevelAnnotation_whenUseClock_thenReturnMockedDateTime() {
        // Given
        final var now = Instant.now(clock);
        Assertions.assertThat(now).isEqualTo(Instant.parse(FixedClock.DEFAULT_LOCAL_INSTANT));
    }

    @FixedClock("2027-01-10T10:00:00Z")
    @Test
    void givenMethodLevelAnnotation_whenUseClock_thenOverrideMockedDateTime() {
        // Given
        final var now = Instant.now(clock);
        Assertions.assertThat(now).isEqualTo(Instant.parse("2027-01-10T10:00:00Z"));
    }
}
```

###### LogbackVerifierExtension

Extend your test class with @ExtendWith(LogbackVerifierExtension.class), to enable support for customized log checks.
Refer to LogVerifier class.

```java

@ExtendWith(LogbackVerifierExtension.class)
class Test {
    @Test
    void test(LogVerifier logVerifier) {
        whatever();
        logVerifier.containsInfo("desired log");
    }
}
```

###### ClearCollections

```java

@ClearCollections("accounts")
class TestIT {
    @Test
    void test() {
        // ...
    }
}
```

Should produce following log message after each test
"Clearing up [accounts] collections. Removed X entries"

```java

@ClearCollections(value = "accounts", shouldDrop = true)
class TestIT {
    @Test
    void test() {
        // ...
    }
}
```

Should produce following log message after each test
`Dropped accounts collection`

###### ClearTables

```java

@ClearTables({"order_items", "orders"})
class TestIT {
    @Test
    void test() {
        // ...
    }
}
```

Deletes all rows from each table in the listed order, so list referencing tables before the tables they reference.
Should produce following log messages after each test
`Deleted X rows from table order_items`, `Deleted X rows from table orders`

```java

@ClearTables(value = {"orders", "order_items"}, mode = ClearMode.TRUNCATE)
class TestIT {
    @Test
    void test() {
        // ...
    }
}
```

Runs one PostgreSQL `TRUNCATE TABLE orders, order_items RESTART IDENTITY`: table order does not matter and identity
columns restart. Should produce following log message after each test
`Truncated [orders, order_items] tables`

`@ClearCollections` and `@ClearTables` clean up after every test method, once the test-managed transaction has
ended:

* Data seeded in `@BeforeAll` is gone after the first test; seed in `@BeforeEach` instead.
* A test class declaring `@TestExecutionListeners` must set `mergeMode = MERGE_WITH_DEFAULTS`, or no cleanup runs.

###### WithMongo and WithPostgres

```java

@WithPostgres
@ClearTables({"order_items", "orders"})
@SpringBootTest
class OrderRepositoryIT {
    // ...
}
```

`@WithPostgres` and `@WithMongo` point the application at a PostgreSQL or MongoDB container. Each container starts on
first use and is shared by every test context in the JVM, so a test run starts one container per database however
many contexts it creates. Use only the annotation for the database your service has, and declare its Testcontainers
module in your test dependencies: `org.testcontainers:testcontainers-postgresql` or
`org.testcontainers:testcontainers-mongodb`.

The images default to `postgres:17.12-alpine` and `mongo:8.0.15`. Override them with the `chassis.test.postgres.image`
and `chassis.test.mongo.image` properties, for example in `application-itest.yaml`:

```yaml
chassis:
  test:
    postgres:
      image: postgres:16.6-alpine
```

A context asking for a different image gets its own container.

###### MetricsVerifierExtension

```java

@ExtendWith(MetricsVerifierExtension.class)
class MetricsIT {
    @Test
    void shouldVerifyMetricValue(MetricsVerifier metricsVerifier) {
        meterRegistry.counter("dummy.metric").increment();
        meterRegistry.counter("dummy.metric").increment();

        metricsVerifier.assertMetric("dummy.metric")
                .hasValueGreaterThan(1.0)
                .hasValueGreaterThanOrEqualTo(2.0)
                .hasValue(2.0);
    }
}
```

**TraceVerifier** - Validate distributed tracing

```java

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
@ExtendWith(TraceVerifierExtension.class)
class TracingIT {
    @Autowired
    RestTestClient restTestClient;

    @Test
    void testTracing(TraceVerifier verifier) {
        // Verify response has valid Trace-Id and Span-Id headers
        HttpHeaders headers = restTestClient.get().uri("/api")
                .exchange()
                .returnResult()
                .getResponseHeaders();
        verifier.assertResponseHasValidTraceHeaders(headers);

        // Verify IDs taken from a W3C traceparent header
        String traceparent = "00-aaaabbbbccccdddd1111222233334444-0011223344556677-01";
        verifier.assertTraceIdValid(verifier.extractTraceIdFromTraceparent(traceparent));
        verifier.assertSpanIdValid(verifier.extractSpanIdFromTraceparent(traceparent));
    }
}
```

`assertResponseHasValidTraceHeaders` also takes the `ResponseEntity` a `TestRestTemplate` or `RestClient` returns.

#### Logging

Application automatically logs information around requests.

for instance:

```
Incoming: method: GET, uri: /api/logs, queryString: ?queryParam=testParam, remoteIp: 127.0.0.1, userAgent: null
[...]
Request completed. Status: 200, duration: 2ms.
```

It also automatically logs collection size if that's the response body.

```
Collection returned on endpoint: /api/logs/withCollection, size: 2, status: 200
```

#### Observability

- Automatic common tags on all metrics
- Trace response headers (Trace-Id, Span-Id) + W3C propagation
- Trace ID in error responses' `instance` (`urn:trace:<trace ID>`)
- Resource attributes (service.name, namespace, environment)

**Configuration:** `chassis.observability.*`

**Full documentation:** [chassis-tools/docs/OBSERVABILITY.md](chassis-tools/docs/OBSERVABILITY.md)

### Changelog:

##### 28.11.2026

* Added `TraceVerifier.assertResponseHasValidTraceHeaders(HttpHeaders)`, for `RestTestClient`
  (`returnResult().getResponseHeaders()`); the `ResponseEntity` variant stays.
* `chassis-tools-test` no longer brings `spring-boot-restclient`, which only `TestRestTemplate` needs: Spring Boot 4.2
  deprecates `TestRestTemplate` for removal in favour of `RestTestClient` (`@AutoConfigureRestTestClient`).
  `UpgradeChassis` adds it to modules that use `TestRestTemplate` or `@AutoConfigureTestRestTemplate`, at test scope
  when only tests use them.
  `chassis-test-app` tests use `RestTestClient`.
* Chassis no longer brings or manages Spring Cloud Contract, which left the Spring Cloud release train:
  `chassis-tools-test` drops `spring-cloud-starter-contract-verifier` and `spring-cloud-contract-stub-runner`,
  `chassis-bom` no longer manages their versions and `chassis-parent` no longer manages
  `spring-cloud-contract-maven-plugin`. `UpgradeChassis` declares them, with the `spring-cloud-contract-dependencies`
  BOM, in modules that use them.
* `chassis-tools-test` brings RestAssured's `spring-mock-mvc` directly; `chassis-bom` manages it at 5.5.7, the version
  Spring Cloud Contract brought.
* Error responses' `instance` is `urn:trace:<trace ID>` instead of the request path, which Spring Framework 7.1 no
  longer sets: RFC 9457 has `instance` identify the error occurrence. `chassis-starter-observability` sets it when a
  trace is active and `chassis.observability.traces.exposeHeaders` is on; otherwise `instance` is absent. Clients that
  read `instance` as the request path must stop.
* `chassis-test-app` makes its outgoing call with `RestClient` instead of `RestTemplate`, which Spring Framework 7.1
  deprecates for removal.
* CI: Claude Code Review passes with a warning instead of failing when the Claude usage limit is reached.

##### 26.11.2026

* Upgraded Spring Boot 4.0.6 -> 4.2.0 (root pom, `chassis-bom`, `chassis-parent` property and
  `spring-boot-starter-parent`).
* Upgraded Spring Cloud 2025.1.1 -> 2026.0.0. `spring-cloud-context` no longer brings `spring-boot-restclient`;
  declare it if your code uses `RestTemplateBuilder` or Boot's auto-configured `RestClient.Builder`.
  `chassis-tools-test` now brings it, so `TestRestTemplate` keeps working in tests.
* Raised explicit pins that Spring Boot 4.2.0 manages at a newer version: Lombok annotation processor
  1.18.46 -> 1.18.48, Surefire and Failsafe 3.5.6 -> 3.6.1 (and `maven-surefire-report-plugin` with them),
  `maven-dependency-plugin` 3.8.1 -> 3.11.0.
* Added `chassis-rewrite`: running the OpenRewrite recipe `io.github.milczekt1.chassis.UpgradeChassis` upgrades a
  service's Chassis version and fixes what the upgrade breaks. See [Upgrading Chassis](#upgrading-chassis).

##### 25.11.2026

* Added `@WithMongo` and `@WithPostgres` test annotations: one MongoDB or PostgreSQL container per test JVM, started on
  first use and shared by every test context. Images are overridable with `chassis.test.mongo.image` and
  `chassis.test.postgres.image`.
* Chassis's own integration tests use them; `chassis-tools-test` now starts 2 containers per run instead of 6.
* Added `@ClearTables` test annotation: deletes (default) or truncates the listed JDBC tables after each test.
* `chassis-tools-test` no longer brings `testcontainers-mongodb` to consumers; declare it in your test dependencies
  to keep using `MongoDBContainer`.
* Removed `ChassisTestMongoCleanupConfiguration`. It was never registered; `@ClearCollections` works as before.
* Fixed `@ClearCollections` docs: the attribute is `shouldDrop`, not `drop`.
* Added Claude Code GitHub workflows: `@claude` mentions on issues and PRs, and an automatic review of every
  PR. Both actions are pinned to commit SHAs (`claude-code-action` v1.0.290, `checkout` v7.0.1).

##### 14.11.2026

* `chassis-parent` is published with the `chassis-bom` import resolved to its own version, so consumers no
  longer have to use the Chassis version as their own.
* `chassis-bom` manages `chassis-dependencies`, so consumers declare it without a version.
* `chassis-parent` no longer imports `spring-cloud-dependencies` itself or defines `spring-cloud-dependencies.version`;
  Spring Cloud comes from the `chassis-bom` import.

##### 11.11.2026

* Bumped Corral to 0.6.0; architecture tests now use Corral's own `CurrentModuleLocations`, replacing the copy
  in `chassis-rules-internal`.

##### 07.11.2026

* Added `chassis-rules-internal`, which runs Corral catalog rules (logging, Spring, testing, Java correctness,
  concurrency and 14 single rules) in every module's tests; existing violations are frozen as debt.
* CI fails when the build changes a Corral freeze store.

##### 04.11.2026

* Release tagging and deploy moved to a new **Publish release** workflow that runs once the release
  PR merges, so `v<version>` tags the commit on `master` instead of an orphaned release-branch
  commit. The release tree is verified before deploy.
* GitHub Actions pinned to commit SHAs (`checkout` v7.0.1, `setup-java` v6.1.0,
  `create-github-app-token` v3.3.0); Dependabot added for actions and Maven.
* Build pipeline uses `setup-java`'s Maven cache and `./mvnw` instead of a custom cache job, and
  skips the Sonar scan on fork PRs.

##### 20.07.2026

* Release workflow now restricts triggering to an allowlist, and after publishing opens a
  `release/v<version>` → `master` PR with **auto-merge** (created via a GitHub App so CI runs).
  The triggerer is credited in the PR body and as commit co-author.

##### 17.07.2026

* Replaced `prepare-release.sh` / `tag-release.sh` with a CI-driven `workflow_dispatch`
  **Release** workflow; `publish-java.yml` is now a manual-only re-publish. Fixes the tag
  landing on the wrong commit and the tag-push-does-not-publish gap.

##### 03.06.2026

* Updated GitHub Actions versions in the CI workflows: `actions/checkout` v4 -> v6, `actions/setup-java` v4 -> v5,
  and `actions/cache` (restore/save) v4 -> v5.
* Added `spring-boot-configuration-processor` to the `maven-compiler-plugin` `annotationProcessorPaths` in both the
  root `chassis` pom and `chassis-parent`. Once `annotationProcessorPaths` is declared, Maven discovers processors
  only from that list, so the Spring Boot processor was being suppressed and no `spring-configuration-metadata.json`
  was generated for `@ConfigurationProperties` classes (e.g. `chassis.observability.*`). Metadata is now produced.
* Upgraded Spring Boot 4.0.3 -> 4.0.6 (root pom, `chassis-bom`, `chassis-parent` property and
  `spring-boot-starter-parent`); kept Spring Cloud 2025.1.1 (latest patch on the SB-4.0-compatible line).
* Aligned versions to the Spring Boot 4.0.6 BOM by removing redundant `chassis-bom` pins it already manages at the
  same version (Lombok, junit:junit, assertj-core, testcontainers-mongodb, h2) and dropping the local `lombok.version`
  property in `chassis-parent`.
* JUnit now follows the SB-managed junit-bom 6.0.3 (removed the `chassis-tools-test` junit-bom 5.14.4 override) and
  archunit-junit5 is unified at 1.4.1 (removed the divergent 1.4.0 pin). Kept intentionally-newer pins (mockito-core
  5.21.0, maven-surefire/failsafe 3.5.6, git-commit-id 9.2.0) to avoid downgrades.

##### 02.06.2026

* Migrated to Java 25 (Spring Boot 4.0.3, Spring Cloud 2025.1.1). CI runners and the `Dockerfile` base image
  (`eclipse-temurin:21.0.5_11-jre` -> `eclipse-temurin:25.0.3_9-jre`) updated to JDK 25.
* Bumped dependencies and plugins for JDK 25 compatibility: spring-cloud-contract-maven-plugin 4.3.1 -> 5.0.2,
  maven-surefire/maven-surefire-report/maven-failsafe 3.5.4 -> 3.5.6, maven-release-plugin 3.1.1 -> 3.3.1,
  git-commit-id-maven-plugin 9.0.2 -> 9.2.0, maven-jxr-plugin 3.3.2 -> 3.6.0, Lombok 1.18.42 -> 1.18.46,
  Guava 33.5.0-jre -> 33.6.0-jre, junit-bom 5.12.2 -> 5.14.4, embedded-mongo 4.11.0 -> 4.22.0,
  testcontainers-mongodb 2.0.3 -> 2.0.5.
* Declared Lombok on the maven-compiler-plugin `annotationProcessorPaths` in both the root `chassis` pom and
  `chassis-parent`. JDK 23+ no longer runs annotation processors discovered only from the classpath, so without this
  `@Slf4j` / `@RequiredArgsConstructor` produced no `log` field or constructor.

##### 04.05.2026

* Extracted observability into new `chassis-starter-observability` module with minimal dependencies (actuator +
  micrometer + opentelemetry). Removed unused `DistributedTracingProperties`.

##### 01.05.2026

* Added `ErrorHandlingDemoController` and slice IT in `chassis-test-app` showcasing every failure mode handled by
  `chassis-starter-errorhandling`.

##### 30.04.2026

* Extracted errorhandling into new `chassis-starter-errorhandling` module with minimal dependencies (web + validation
  only).

##### 28.02.2026

* Added observability test utilities in `chassis-tools-test`:
    * Added `MetricsVerifierExtension`
    * Added `TraceVerifierExtension`

* Automatic export of metric/logs/traces with agent
    * **Metrics**: Automatic common tags and resource attributes
    * **Tracing**: Response header exposure (Trace-Id, Span-Id), W3C propagation, sampling controls
    * **Auto Instrumentation**: Spring MVC, RestTemplate, WebClient (via OpenTelemetry Java Agent)

##### 23.02.2026

* Springboot 3.5.10 -> 4.0.3
* Spring Cloud 2025.0.1 -> 2025.1.1
* Undertow -> Tomcat

##### 27.01.2026

* Springboot 3.4.4 -> 3.5.10

##### 30.10.2025

* Added support for logging around requests
* Dropped support for previous logging configuration under `budget.chassis.http-logging.*`.

##### 28.10.2025

Added @ClearCollections test annotation and docker-compose support for test app only.

##### 18.10.2025

Added @FixedClock and LogbackVerifierExtension to test fixtures.

##### 13.04.2025

###### Dropped openapi parent support

* It's not necessary for now, maybe it will come back in the future.

###### Dependencies update

* SpringBoot 3.4.4
* Java 21

###### CI

* updated to java 21 and mvn wrapper to 3.9.9
* Dockerized test app

##### 03.12.2024

* Reimplemented first cross cutting concern [Exception handling with problem detail response](#exception-handling)

##### 09.11.2024

###### Major refactoring of modules

* chassis-dependencies -> all compile dependencies for microservice
* chassis-bom -> bill of materials
* renamed module chassis-test-tools -> chassis-tools-test
* chassis-test-app -> module with application for tests.
* chassis-tools -> single module with cross cutting concern functionalities

###### Changed test execution and reporting

Unit tests and integration tests are executed separately.
Integration tests need to end with *IT suffix.

###### CI:

Removed external microservices verification from workflow

##### 28.01.2024:

- Dependency management for lombok in bom.
- Jacoco verification during verify stage instead of test
- added @ControllerTest annotation to use in tests

##### 18.01.2024:

- Springboot 3.1.0 -> 3.2.1
- junit-5 5.9.3 -> 5.10.1
- updated mockito and assertj
- spring-cloud-dependencies 2022.0.3 -> 2023.0.0
- cucumber 7.6.0 -> 7.15.0
- Decommission password-management support in CI/CD
##### 08.06.2023:
- Springboot 3.0.4 -> 3.1.0
- junit-5 5.9.2 -> 5.9.3
- spring-cloud-dependencies 2022.0.1 -> 2022.0.3
##### 10.04.2023:
- Dependency management for test containers.
- Added missing auto configurations
- Removed dummy RestTools.java
##### 08.04.2023:
- Springboot 2.7.8 -> 3.0.4
- Added @ChassisApplication annotation. Should replace @SpringBootApplication
- Renamed chassis-settings module to chassis-bom (breaking change)
- Renamed Maven properties: chassis.dependencies.springboot.version -> chassis.springboot.version, chassis.dependencies.springcloudtrain.version -> chassis.springcloudtrain.version, chassis.dependencies.springcloud.version -> chassis.springcloud.version, chassis.dependencies.openapi.version -> chassis.openapi.version (breaking change)
- Dropped distributed tracing support.
- Upgrade of various dependencies
- Replaced embedded mongo dependency (as in spring migration guide)
```xml
<dependency>
  <groupId>de.flapdoodle.embed</groupId>
  <artifactId>de.flapdoodle.embed.mongo</artifactId>
  <version>3.5.1</version>
</dependency>
 ```
->
```xml
<dependency>
  <groupId>de.flapdoodle.embed</groupId>
  <artifactId>de.flapdoodle.embed.mongo.spring30x</artifactId>
  <version>4.6.2</version>
</dependency>
 ```
##### 6.07.2022:
- Springboot 2.4.9 -> 2.7.1 (one by one).
- Many dependencies upgrade.
- New parent for API modules.

##### 15.12.2021:
 - Extended actuator info endpoint. Example:

```json
{
    "git": {
        "branch": "develop",
        "commit": {
            "id": "ac9e2d7",
           "time": "2021-09-16T13:00:18Z"
        }
     },
    "build": {
        "springbootVersion": "2.4.9",
        "version": "0.7.0-SNAPSHOT",
        "artifact": "budget-management",
        "name": "budget-management",
        "time": "2021-12-15T18:57:44.209Z",
        "chassisVersion": "develop",
        "group": "pl.konradboniecki.budget"
    }
}
```
##### 25.07.2021:
 - Springboot 2.4.9
##### 31.07.2020:
 - Springboot 2.3.2.RELEASE

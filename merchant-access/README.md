# PayLite Merchant Access

Merchant Access owns merchant registration and identity data for PayLite. Registration creates a merchant in `PENDING` and its first `MERCHANT_ADMIN` in one transaction. It applies input and password validation, hashes the password with BCrypt, records a successful registration audit event, and writes a welcome notification after commit.

## Stack

Java 21, Maven, Spring Boot 3.5.16, Spring MVC, Spring Security, Bean Validation, Spring Data JPA and Hibernate, H2 in PostgreSQL compatibility mode, Liquibase, springdoc OpenAPI 2.10.1, and SLF4J with Logback. Tests use JUnit 5, Mockito and MockMvc.

## Run locally

From `merchant-access/`, run `mvn spring-boot:run` with Java 21. The service listens on `127.0.0.1:8081`. Swagger UI is at [swagger-ui.html](http://127.0.0.1:8081/swagger-ui.html) and the OpenAPI JSON is at [v3/api-docs](http://127.0.0.1:8081/v3/api-docs). The development database defaults to `./data/merchant-access-local`. Liquibase applies the module schema and Hibernate validates it on startup.

For a disposable smoke test, use a separate PowerShell session and run the following from the module directory. Use synthetic identities for registration and inspect only the generated email file.

```powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:h2:mem:merchant_access_smoke;MODE=PostgreSQL;DEFAULT_NULL_ORDERING=HIGH;INIT=CREATE SCHEMA IF NOT EXISTS MERCHANT_ACCESS'
$env:PAYLITE_EMAIL_LOG_DIRECTORY = Join-Path ([IO.Path]::GetTempPath()) ('paylite-smoke-' + [guid]::NewGuid())
mvn spring-boot:run
```

## Current API

| Method | Path | Behavior |
| --- | --- | --- |
| GET | `/api/health` | Returns the module name and `UP`. |
| POST | `/api/v1/merchants/register` | Accepts `merchantName`, `merchantEmail`, `adminName`, `adminEmail` and `password`. Returns 201 with merchant and admin UUIDs, merchant name and email, status and creation time. |

Registration returns problem details for invalid requests (400) and duplicate emails (409 with `MERCHANT_EMAIL_EXISTS` or `USER_EMAIL_EXISTS`). Safe incoming `X-Correlation-Id` values are echoed. The service generates a UUID for absent or invalid values and uses the effective ID for request logs and registration audit.

## Logging and tests

The Logback email appender writes to `logs/emails.log` relative to the module working directory by default. Set `paylite.email.log-directory` or the `PAYLITE_EMAIL_LOG_DIRECTORY` environment variable to choose the directory. The filename is `emails.log`.

Run the full suite from `merchant-access/` with `mvn clean test`. Spring integration tests use the `test` profile, in-memory H2 and the real logging configuration. The profile directs each Boot logging initialization to a fresh UUID directory under `${java.io.tmpdir}/paylite-email-tests/`. The welcome-file test reads the active Logback output to verify the correlation ID, a single notification on commit and no notification on rollback.

On Windows, if Mockito reports an attach-pipe failure, use the cached Mockito version as a Surefire startup agent. For the current dependency version, run the following in PowerShell.

```powershell
$agent = Join-Path $env:USERPROFILE '.m2/repository/org/mockito/mockito-core/5.17.0/mockito-core-5.17.0.jar'
mvn clean test "-DargLine=-javaagent:$agent"
```

## Design patterns

- **State.** `Merchant` persists its `MerchantStatus` and delegates to the corresponding domain state. Pending can be approved or rejected, active can be suspended, and suspended can be reactivated. Rejected is terminal. Distinct approval and reactivation operations protect their separate starting states. The entity applies a legal transition and its timestamp together.
- **Observer.** Registration publishes `MerchantRegisteredEvent`. `MerchantEmailListener` observes it after commit, so a rolled-back registration produces no welcome notification.
- **Adapter.** `LogEmailSender` implements `EmailSender` and adapts recipient, subject and body to a sanitized Logback entry. The workflow can use a different email adapter through the same interface. Development file logging has no durable-delivery or retry guarantee.

## Known gaps

The current HTTP surface covers health and registration. P2 covers login, RS256 JWTs, refresh and logout, operational permissions and login lockout. P3 covers platform-admin lifecycle APIs, lifecycle audit and approval email. P4 covers merchant team management and its authorization and audit rules. P5 covers shared contract publication and cross-module verification.

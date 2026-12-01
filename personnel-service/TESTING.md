# Personnel PostgreSQL tests

Use JDK 25 and an empty, disposable PostgreSQL database dedicated to each full run. Use a test role that owns the database so Flyway can apply all migrations. Do not supply application or production database credentials.

From this service directory, configure the test connection and execute the complete suite:

```powershell
$env:PERSONNEL_TEST_JDBC_URL = 'jdbc:postgresql://127.0.0.1:5432/personnel_test'
$env:PERSONNEL_TEST_DB_USER = 'personnel_test'
$env:PERSONNEL_TEST_DB_PASSWORD = '<local test password>'
.\mvnw.cmd -Ppostgres-test clean test
```

On Linux or macOS, export the same environment variables and use `./mvnw -Ppostgres-test clean test`. Add `-o` if all Maven dependencies are cached. Database provisioning and shutdown are managed separately from Maven; no PowerShell script is required.

The Maven profile activates the Spring `test` profile for every test context, including classes without `@ActiveProfiles`. The connection properties exist only under `src/test/resources/`. Missing URL or username variables fail configuration rather than selecting an application database. A password may be empty for an isolated local test server configured accordingly.

The profile writes builds to `target-postgres/` and reports to `target-postgres/surefire-reports/`, separately from editor builds in `target/`. Flyway applies migrations V1 through V3 and Hibernate validates the resulting schema. An additional test verifies the actual PostgreSQL database product, migration versions, mandatory CNPJ and mandatory boolean activation columns.

The suite covers HR and company-administration permissions, company-scoped departments and contracts, company-filtered pagination and totals, denied-write preservation, duplicate-CNPJ concurrency, salary history, internal payroll input endpoints, and default-deny/error handling. JWT authorization tests mock JwtDecoder; cryptographic tests use RSA-signed JWTs and a local JWKS HTTP server, without a live Keycloak server.

Use a fresh database for each full run. Tests create fictional records and perform cleanup, but a failed run can leave fixtures. After collecting results, shut down or remove the disposable database through the mechanism used to provision it. Keep the `PERSONNEL_TEST_*` variables confined to the test session; they are unnecessary when running the application.

# Payroll tests

Use JDK 25. The default suite runs with H2 in PostgreSQL compatibility mode:

```powershell
.\mvnw.cmd test
```

## PostgreSQL integration tests

Create two empty PostgreSQL databases dedicated to this run: `payroll_test` and `outbox_test`. Use a test role that owns both databases so Flyway can create tables and the rollback tests can temporarily add constraints.

From the service directory, configure the connections and run the full suite:

```powershell
$env:PAYROLL_TEST_JDBC_URL = 'jdbc:postgresql://127.0.0.1:5432/payroll_test'
$env:PAYROLL_TEST_OUTBOX_JDBC_URL = 'jdbc:postgresql://127.0.0.1:5432/outbox_test'
$env:PAYROLL_TEST_DB_USER = 'payroll_test'
$env:PAYROLL_TEST_DB_PASSWORD = '<local test password>'
.\mvnw.cmd -Ppostgres-test clean test
```

On Linux or macOS, export the same variables and use `./mvnw -Ppostgres-test clean test`. Add `-o` when all Maven dependencies are already cached.

The profile uses `target-postgres/` so editor builds in `target/` do not replace classes during the run. Reports are written to `target-postgres/surefire-reports/`. Flyway applies the production migrations and Hibernate validates the schema. Additional assertions verify that both connections actually use PostgreSQL and that the main schema contains all five migrations and native JSONB/BYTEA columns. The profile fails if either connection falls back to H2.

The databases must be separate and disposable: tests persist fictional fixtures and temporarily add constraints to check transaction rollback. Start each full run with fresh databases. Database provisioning and shutdown are managed separately from Maven. Keep these variables unset for the default H2 suite. Do not supply production credentials or database URLs.

The suite covers authorization and denied-write preservation, company-filtered page contents and totals, snapshot persistence, calculation, closing/outbox rollback, concurrent operations, idempotent summaries and generated PDF persistence. Kafka, RabbitMQ and personnel-service integrations remain mocked or disabled as configured by the tests; this is real-database validation, not an end-to-end broker test.

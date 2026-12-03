package com.payrollsevice.payroll_service;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class PayrollServiceApplicationTests {

    @Autowired
    private DataSource dataSource;

    @Test
    @EnabledIfSystemProperty(named = "payroll.test.require-postgres", matches = "true")
    void usesPostgresWithFlywayMigrationsAndNativeColumnTypes() throws Exception {
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            assertThat(connection.getMetaData().getDatabaseProductName()).isEqualTo("PostgreSQL");
            try (var result = statement.executeQuery("SELECT count(*) FROM flyway_schema_history WHERE success")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getInt(1)).isEqualTo(10);
            }
            try (var result = statement.executeQuery("SELECT udt_name FROM information_schema.columns "
                    + "WHERE table_schema = 'public' AND table_name = 'tb_payroll' AND column_name = 'snapshot_payload'")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString(1)).isEqualTo("jsonb");
            }
            try (var result = statement.executeQuery("SELECT udt_name FROM information_schema.columns "
                    + "WHERE table_schema = 'public' AND table_name = 'tb_payslip_document' AND column_name = 'pdf'")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString(1)).isEqualTo("bytea");
            }
        }
    }

	@Test
	void contextLoads() {
	}

}

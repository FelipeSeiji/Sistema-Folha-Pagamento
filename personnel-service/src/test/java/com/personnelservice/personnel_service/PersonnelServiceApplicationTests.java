package com.personnelservice.personnel_service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class PersonnelServiceApplicationTests {

    @Autowired
    private DataSource dataSource;

    @Test
    @EnabledIfSystemProperty(named = "personnel.test.require-postgres", matches = "true")
    void usesPostgresWithAllPersonnelMigrations() throws Exception {
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            assertThat(connection.getMetaData().getDatabaseProductName()).isEqualTo("PostgreSQL");
            try (var result = statement.executeQuery(
                    "SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank")) {
                var versions = new ArrayList<String>();
                while (result.next()) {
                    versions.add(result.getString(1));
                }
                assertThat(versions).containsExactly("1", "2", "3");
            }
            try (var result = statement.executeQuery("SELECT udt_name, is_nullable FROM information_schema.columns "
                    + "WHERE table_schema = 'public' AND table_name = 'tb_company' AND column_name = 'cnpj'")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString("is_nullable")).isEqualTo("NO");
            }
            try (var result = statement.executeQuery("SELECT udt_name, is_nullable FROM information_schema.columns "
                    + "WHERE table_schema = 'public' AND table_name = 'tb_employee' AND column_name = 'active'")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString("udt_name")).isEqualTo("bool");
                assertThat(result.getString("is_nullable")).isEqualTo("NO");
            }
        }
    }

	@Test
	void contextLoads() {
	}

}

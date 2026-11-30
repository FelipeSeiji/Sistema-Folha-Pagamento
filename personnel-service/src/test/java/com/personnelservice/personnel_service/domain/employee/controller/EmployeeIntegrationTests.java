package com.personnelservice.personnel_service.domain.employee.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.jayway.jsonpath.JsonPath;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EmployeeIntegrationTests {
    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private JwtDecoder decoder;

    @BeforeEach
    void configureTokens() {
        when(decoder.decode("hr-token")).thenReturn(jwt(List.of("HR")));
        when(decoder.decode("finance")).thenReturn(jwt(List.of("FINANCE")));
        when(decoder.decode("no-role")).thenReturn(jwt(List.of()));
        when(decoder.decode("admin-only")).thenReturn(jwt(List.of("COMPANY_ADMIN")));
        when(decoder.decode("bad")).thenThrow(new BadJwtException("Invalid token"));
    }

    @Test
    void createsAndFindsEmployeeAndRejectsInvalidOrDuplicateRequests() throws Exception {
        String cpf = String.format(Locale.ROOT, "%011d", ThreadLocalRandom.current().nextLong(100_000_000_000L));
        URI endpoint = URI.create("http://127.0.0.1:" + port + "/employee");

        try (HttpClient client = HttpClient.newHttpClient()) {
            assertThat(post(client, endpoint, "123", "employee@example.test").statusCode()).isEqualTo(400);
            assertThat(post(client, endpoint, cpf, "invalid-email").statusCode()).isEqualTo(400);

            var created = post(client, endpoint, cpf, "employee@example.test");
            assertThat(created.statusCode()).isEqualTo(201);
            UUID id = jdbc.queryForObject("SELECT id FROM tb_employee WHERE cpf = ?", UUID.class, cpf);
            URI location = URI.create(created.headers().firstValue("Location").orElseThrow());
            assertThat(location).isEqualTo(URI.create(endpoint + "/" + id));
            assertThat(created.body()).contains(id.toString(), cpf, "Employee Test", "employee@example.test");

            var found = client.send(authorized(location).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString());
            assertThat(found.statusCode()).isEqualTo(200);
            assertThat(found.body()).isEqualTo(created.body());
            URI pageUri = URI.create("http://127.0.0.1:" + port + "/employee?page=0&size=1");
            var page = client.send(authorized(pageUri).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString());
            assertThat(page.statusCode()).isEqualTo(200);
            assertThat(JsonPath.<Integer>read(page.body(), "$.page.number")).isZero();
            assertThat(JsonPath.<Integer>read(page.body(), "$.page.size")).isEqualTo(1);
            assertThat(JsonPath.<Integer>read(page.body(), "$.content.length()")).isEqualTo(1);


            assertThat(post(client, endpoint, cpf, "other@example.test").statusCode()).isEqualTo(409);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_employee WHERE cpf = ?", Long.class, cpf))
                .isEqualTo(1L);

            var missing = client.send(authorized(URI.create(endpoint + "/" + UUID.randomUUID()))
                .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.discarding());
            assertThat(missing.statusCode()).isEqualTo(404);

            URI updateUri = location;
            String updatedPayload = """
                {"name":"Updated Employee","email":"updated@example.test"}
                """;
            var updated = put(client, updateUri, updatedPayload);
            assertThat(updated.statusCode()).isEqualTo(200);
            assertThat(updated.body()).contains("Updated Employee", "updated@example.test", cpf);

            assertThat(put(client, updateUri, """
                {"name":"Updated Employee","email":"bad-email"}
                """).statusCode()).isEqualTo(400);
            URI missingUpdateUri = URI.create("http://127.0.0.1:" + port + "/employee/" + UUID.randomUUID());
            assertThat(put(client, missingUpdateUri, updatedPayload).statusCode()).isEqualTo(404);

            var persisted = client.send(authorized(updateUri).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString());
            assertThat(persisted.statusCode()).isEqualTo(200);
            assertThat(persisted.body()).isEqualTo(updated.body());

            var deactivate = authorized(updateUri).timeout(Duration.ofSeconds(10)).DELETE().build();
            assertThat(client.send(deactivate, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(204);
            assertThat(client.send(deactivate, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(204);
            var historical = client.send(authorized(updateUri).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString());
            assertThat(historical.statusCode()).isEqualTo(200);
            assertThat(JsonPath.<Boolean>read(historical.body(), "$.active")).isFalse();
            assertThat(put(client, updateUri, updatedPayload).statusCode()).isEqualTo(409);

            var activePage = client.send(authorized(pageUri).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString());
            assertThat(activePage.statusCode()).isEqualTo(200);
            assertThat(JsonPath.<java.util.List<String>>read(activePage.body(), "$.content[*].id"))
                .doesNotContain(id.toString());
            assertThat(jdbc.queryForObject("SELECT active FROM tb_employee WHERE id = ?", Boolean.class, id))
                .isFalse();
        } finally {
            jdbc.update("DELETE FROM tb_employee WHERE cpf = ?", cpf);
        }
    }

    private HttpResponse<String> post(HttpClient client, URI endpoint, String cpf, String email) throws Exception {
        var request = authorized(endpoint).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(
                "{\"cpf\":\"" + cpf + "\",\"name\":\"Employee Test\",\"email\":\"" + email + "\"}"))
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> put(HttpClient client, URI uri, String body) throws Exception {
        var request = authorized(uri).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder authorized(URI uri) {
        return HttpRequest.newBuilder(uri).header("Authorization", "Bearer hr-token");
    }

    private Jwt jwt(List<String> roles) {
        return Jwt.withTokenValue("test-token").header("alg", "RS256").subject("employee-test")
            .claim("realm_access", Map.of("roles", roles)).build();
    }

    @Test
    void rejectsUnauthorizedRequestsWithoutChangingEmployees() throws Exception {
        UUID employee = UUID.randomUUID();
        String cpf = String.format(Locale.ROOT, "%011d", ThreadLocalRandom.current().nextLong(100_000_000_000L));
        String deniedCpf = String.format(Locale.ROOT, "%011d", (Long.parseLong(cpf) + 1) % 100_000_000_000L);
        try (HttpClient client = HttpClient.newHttpClient()) {
            jdbc.update("INSERT INTO tb_employee (id, cpf, name, email) VALUES (?, ?, ?, ?)",
                employee, cpf, "Original", "original@example.test");
            for (String token : new String[] {null, "bad", "finance", "no-role", "admin-only"}) {
                int expected = token == null || token.equals("bad") ? 401 : 403;
                assertThat(send(client, "GET", "/employee", null, token).statusCode()).isEqualTo(expected);
                assertThat(send(client, "GET", "/employee/" + employee, null, token).statusCode()).isEqualTo(expected);
                String body = "{\"cpf\":\"" + deniedCpf + "\",\"name\":\"Denied\",\"email\":\"denied@example.test\"}";
                assertThat(send(client, "POST", "/employee", body, token).statusCode()).isEqualTo(expected);
                assertThat(send(client, "PUT", "/employee/" + employee, body, token).statusCode()).isEqualTo(expected);
                assertThat(send(client, "DELETE", "/employee/" + employee, null, token).statusCode()).isEqualTo(expected);
                assertThat(jdbc.queryForObject("SELECT name FROM tb_employee WHERE id = ?", String.class, employee)).isEqualTo("Original");
                assertThat(jdbc.queryForObject("SELECT email FROM tb_employee WHERE id = ?", String.class, employee)).isEqualTo("original@example.test");
                assertThat(jdbc.queryForObject("SELECT cpf FROM tb_employee WHERE id = ?", String.class, employee)).isEqualTo(cpf);
                assertThat(jdbc.queryForObject("SELECT active FROM tb_employee WHERE id = ?", Boolean.class, employee)).isTrue();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM tb_employee WHERE cpf = ?", Integer.class, deniedCpf)).isZero();
            }
        } finally {
            jdbc.update("DELETE FROM tb_employee WHERE id = ?", employee);
            jdbc.update("DELETE FROM tb_employee WHERE cpf = ?", deniedCpf);
        }
    }

    private HttpResponse<String> send(HttpClient client, String method, String path, String body, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return client.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}

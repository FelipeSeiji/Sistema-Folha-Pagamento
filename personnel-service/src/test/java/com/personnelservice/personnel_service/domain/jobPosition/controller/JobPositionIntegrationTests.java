package com.personnelservice.personnel_service.domain.jobPosition.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.List;
import java.util.Map;

import com.jayway.jsonpath.JsonPath;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class JobPositionIntegrationTests {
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
    void registersAndReadsPosition() throws Exception {
        UUID position = null;
        try (HttpClient client = HttpClient.newHttpClient()) {
            assertThat(post(client, "/job-position", """
                {"name":""}
                """).statusCode()).isEqualTo(400);
            var created = post(client, "/job-position", """
                {"name":"Reviewer","description":"Test position"}
                """);
            assertThat(created.statusCode()).isEqualTo(201);
            URI location = URI.create(created.headers().firstValue("Location").orElseThrow());
            position = UUID.fromString(location.getPath().substring(location.getPath().lastIndexOf('/') + 1));
            verifyCreatedAndReadable(client, created, "/job-position", "Reviewer");
            URI pageUri = URI.create("http://127.0.0.1:" + port + "/job-position?page=0&size=1");
            var page = client.send(authorized(pageUri).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString());
            assertThat(page.statusCode()).isEqualTo(200);
            assertThat(JsonPath.<Integer>read(page.body(), "$.page.number")).isZero();
            assertThat(JsonPath.<Integer>read(page.body(), "$.page.size")).isEqualTo(1);
            assertThat(JsonPath.<Integer>read(page.body(), "$.content.length()")).isEqualTo(1);


            URI updateUri = uri("/job-position/" + position);
            String updatedPayload = """
                {"name":"Updated Position","description":"Updated description"}
                """;
            var updated = put(client, updateUri, updatedPayload);
            assertThat(updated.statusCode()).isEqualTo(200);
            assertThat(updated.body()).contains("Updated Position", "Updated description");

            assertThat(put(client, updateUri, """
                {"name":" "}
                """).statusCode()).isEqualTo(400);
            URI missingUpdateUri = URI.create("http://127.0.0.1:" + port + "/job-position/" + UUID.randomUUID());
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
                .doesNotContain(position.toString());
            assertThat(jdbc.queryForObject("SELECT active FROM tb_job_position WHERE id = ?", Boolean.class, position))
                .isFalse();
        } finally {
            if (position != null) {
                jdbc.update("DELETE FROM tb_job_position WHERE id = ?", position);
            }
        }
    }

    private UUID verifyCreatedAndReadable(HttpClient client, HttpResponse<String> created, String path, String value)
            throws Exception {
        assertThat(created.statusCode()).isEqualTo(201);
        URI location = URI.create(created.headers().firstValue("Location").orElseThrow());
        UUID id = UUID.fromString(location.getPath().substring(location.getPath().lastIndexOf('/') + 1));
        assertThat(location).isEqualTo(uri(path + "/" + id));
        assertThat(created.body()).contains(id.toString(), value);

        var found = client.send(authorized(location).timeout(Duration.ofSeconds(10)).build(),
            HttpResponse.BodyHandlers.ofString());
        assertThat(found.statusCode()).isEqualTo(200);
        assertThat(found.body()).isEqualTo(created.body());

        var missing = client.send(authorized(uri(path + "/" + UUID.randomUUID()))
            .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.discarding());
        assertThat(missing.statusCode()).isEqualTo(404);
        return id;
    }

    private HttpResponse<String> post(HttpClient client, String path, String body) throws Exception {
        var request = authorized(uri(path)).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> put(HttpClient client, URI uri, String body) throws Exception {
        var request = authorized(uri).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void rejectsUnauthorizedRequestsWithoutChangingRecords() throws Exception {
        UUID position = UUID.randomUUID();
        String deniedName = "Denied-" + UUID.randomUUID();
        try (HttpClient client = HttpClient.newHttpClient()) {
            jdbc.update("INSERT INTO tb_job_position (id, name, description) VALUES (?, ?, ?)",
                position, "Original", "Original description");
            for (String token : new String[] {null, "bad", "finance", "no-role", "admin-only"}) {
                int expected = token == null || token.equals("bad") ? 401 : 403;
                assertThat(send(client, "GET", "/job-position", null, token).statusCode()).isEqualTo(expected);
                assertThat(send(client, "GET", "/job-position/" + position, null, token).statusCode()).isEqualTo(expected);
                String body = "{\"name\":\"" + deniedName + "\",\"description\":\"Denied\"}";
                assertThat(send(client, "POST", "/job-position", body, token).statusCode()).isEqualTo(expected);
                assertThat(send(client, "PUT", "/job-position/" + position, body, token).statusCode()).isEqualTo(expected);
                assertThat(send(client, "DELETE", "/job-position/" + position, null, token).statusCode()).isEqualTo(expected);
                assertThat(jdbc.queryForObject("SELECT name FROM tb_job_position WHERE id = ?", String.class, position)).isEqualTo("Original");
                assertThat(jdbc.queryForObject("SELECT description FROM tb_job_position WHERE id = ?", String.class, position)).isEqualTo("Original description");
                assertThat(jdbc.queryForObject("SELECT active FROM tb_job_position WHERE id = ?", Boolean.class, position)).isTrue();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM tb_job_position WHERE name = ?", Integer.class, deniedName)).isZero();
            }
        } finally {
            jdbc.update("DELETE FROM tb_job_position WHERE id = ?", position);
            jdbc.update("DELETE FROM tb_job_position WHERE name = ?", deniedName);
        }
    }

    private HttpResponse<String> send(HttpClient client, String method, String path, String body, String token) throws Exception {
        var builder = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return client.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder authorized(URI uri) {
        return HttpRequest.newBuilder(uri).header("Authorization", "Bearer hr-token");
    }

    private Jwt jwt(List<String> roles) {
        return Jwt.withTokenValue("test-token").header("alg", "RS256").subject("job-position-test")
            .claim("realm_access", Map.of("roles", roles)).build();
    }
}

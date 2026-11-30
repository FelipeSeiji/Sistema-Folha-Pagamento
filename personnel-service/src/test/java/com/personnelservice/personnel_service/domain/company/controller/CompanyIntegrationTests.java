package com.personnelservice.personnel_service.domain.company.controller;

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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadLocalRandom;

import com.jayway.jsonpath.JsonPath;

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
class CompanyIntegrationTests {

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private JwtDecoder decoder;

    @Test
    void concurrentRequestsWithTheSameCnpjCreateOnlyOneCompany() throws Exception {
        when(decoder.decode("admin")).thenReturn(jwt(List.of("HR", "COMPANY_ADMIN"), List.of()));
        String prefix = String.format(Locale.ROOT, "%08d", ThreadLocalRandom.current().nextInt(100_000_000));
        String cnpj = prefix + "T00142";
        String formatted = prefix.substring(0, 2) + "." + prefix.substring(2, 5) + "."
            + prefix.substring(5) + "/t001-42";

        try (HttpClient client = HttpClient.newHttpClient()) {
            var first = client.sendAsync(request(formatted), HttpResponse.BodyHandlers.discarding());
            var second = client.sendAsync(request(cnpj), HttpResponse.BodyHandlers.discarding());

            assertThat(new int[] {first.get(10, TimeUnit.SECONDS).statusCode(),
                second.get(10, TimeUnit.SECONDS).statusCode()}).containsExactlyInAnyOrder(201, 409);

            UUID companyId = jdbc.queryForObject("SELECT id FROM tb_company WHERE cnpj = ?", UUID.class, cnpj);
            when(decoder.decode("hr-token")).thenReturn(jwt(List.of("HR"), List.of(companyId.toString())));
            URI pageUri = URI.create("http://127.0.0.1:" + port + "/company?page=0&size=1");
            var page = client.send(authorized(pageUri).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString());
            assertThat(page.statusCode()).isEqualTo(200);
            assertThat(JsonPath.<Integer>read(page.body(), "$.page.number")).isZero();
            assertThat(JsonPath.<Integer>read(page.body(), "$.page.size")).isEqualTo(1);
            assertThat(JsonPath.<Integer>read(page.body(), "$.content.length()")).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_company WHERE cnpj = ?", Long.class, cnpj))
                .isEqualTo(1L);

            URI updateUri = URI.create("http://127.0.0.1:" + port + "/company/" + companyId);
            String updatedPayload = """
                {"legalName":"Updated Company"}
                """;
            var updated = put(client, updateUri, updatedPayload);
            assertThat(updated.statusCode()).isEqualTo(200);
            assertThat(updated.body()).contains("Updated Company", cnpj);

            assertThat(put(client, updateUri, """
                {"legalName":" "}
                """).statusCode()).isEqualTo(400);
            UUID missingCompany = UUID.randomUUID();
            when(decoder.decode("hr-token")).thenReturn(jwt(List.of("HR"), List.of(companyId.toString(), missingCompany.toString())));
            URI missingUpdateUri = URI.create("http://127.0.0.1:" + port + "/company/" + missingCompany);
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
                .doesNotContain(companyId.toString());
            assertThat(jdbc.queryForObject("SELECT active FROM tb_company WHERE id = ?", Boolean.class, companyId))
                .isFalse();
        } finally {
            jdbc.update("DELETE FROM tb_company WHERE cnpj = ?", cnpj);
        }
    }

    private HttpRequest request(String cnpj) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/company"))
            .timeout(Duration.ofSeconds(10))
            .header("Authorization", "Bearer admin")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(
                "{\"cnpj\":\"" + cnpj + "\",\"legalName\":\"Concurrency test\"}"))
            .build();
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

    private Jwt jwt(List<String> roles, List<String> companies) {
        return Jwt.withTokenValue("test-token").header("alg", "RS256").subject("company-test")
            .claim("realm_access", Map.of("roles", roles)).claim("company_ids", companies).build();
    }

    @Test
    void restrictsCompaniesBeforePaginationAndPreservesDeniedRecords() throws Exception {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID foreign = UUID.randomUUID();
        String prefix = String.format(Locale.ROOT, "%08d", ThreadLocalRandom.current().nextInt(100_000_000));
        when(decoder.decode("hr-token")).thenReturn(jwt(List.of("HR"), List.of(first.toString(), second.toString())));
        when(decoder.decode("finance")).thenReturn(jwt(List.of("FINANCE"), List.of(first.toString())));
        when(decoder.decode("foreign")).thenReturn(jwt(List.of("HR"), List.of(foreign.toString())));
        when(decoder.decode("admin-only")).thenReturn(jwt(List.of("COMPANY_ADMIN"), List.of(first.toString())));
        when(decoder.decode("admin")).thenReturn(jwt(List.of("HR", "COMPANY_ADMIN"), List.of()));
        when(decoder.decode("empty")).thenReturn(jwt(List.of("HR"), List.of()));
        when(decoder.decode("bad")).thenThrow(new BadJwtException("Invalid token"));
        try (HttpClient client = HttpClient.newHttpClient()) {
            jdbc.update("INSERT INTO tb_company (id, cnpj, legal_name) VALUES (?, ?, ?), (?, ?, ?), (?, ?, ?)",
                first, prefix + "C00142", "A", second, prefix + "C00242", "C", foreign, prefix + "C00342", "B");
            String payload = "{\"cnpj\":\"" + prefix + "C00442\",\"legalName\":\"Denied\"}";
            for (String token : new String[] {null, "bad", "finance", "foreign", "empty", "admin-only", "admin"}) {
                int expected = token == null || token.equals("bad") ? 401 : 403;
                assertThat(send(client, "GET", "/company/" + first, null, token).statusCode()).isEqualTo(expected);
                assertThat(send(client, "PUT", "/company/" + first, "{\"legalName\":\"Denied\"}", token).statusCode()).isEqualTo(expected);
                assertThat(send(client, "DELETE", "/company/" + first, null, token).statusCode()).isEqualTo(expected);
            }
            for (String token : new String[] {null, "bad", "finance", "hr-token", "foreign", "empty", "admin-only"}) {
                assertThat(send(client, "POST", "/company", payload, token).statusCode())
                    .isEqualTo(token == null || token.equals("bad") ? 401 : 403);
            }
            for (String token : new String[] {null, "bad", "finance", "admin-only"}) {
                assertThat(send(client, "GET", "/company", null, token).statusCode())
                    .isEqualTo(token == null || token.equals("bad") ? 401 : 403);
            }
            for (int page = 0; page < 2; page++) {
                var result = send(client, "GET", "/company?size=1&sort=legalName&page=" + page, null, "hr-token");
                assertThat(result.statusCode()).isEqualTo(200);
                assertThat(JsonPath.<Integer>read(result.body(), "$.page.totalElements")).isEqualTo(2);
                assertThat(JsonPath.<Integer>read(result.body(), "$.page.totalPages")).isEqualTo(2);
                assertThat(JsonPath.<List<String>>read(result.body(), "$.content[*].id"))
                    .containsExactly((page == 0 ? first : second).toString());
            }
            var empty = send(client, "GET", "/company", null, "empty");
            assertThat(empty.statusCode()).isEqualTo(200);
            assertThat(JsonPath.<Integer>read(empty.body(), "$.page.totalElements")).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM tb_company WHERE cnpj LIKE ?", Integer.class, prefix + "C%")).isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT legal_name FROM tb_company WHERE id = ?", String.class, first)).isEqualTo("A");
            assertThat(jdbc.queryForObject("SELECT active FROM tb_company WHERE id = ?", Boolean.class, first)).isTrue();
        } finally {
            jdbc.update("DELETE FROM tb_company WHERE cnpj LIKE ?", prefix + "C%");
        }
    }

    private HttpResponse<String> send(HttpClient client, String method, String path, String body, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return client.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}

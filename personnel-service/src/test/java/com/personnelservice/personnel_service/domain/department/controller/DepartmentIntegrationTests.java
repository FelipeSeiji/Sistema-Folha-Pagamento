package com.personnelservice.personnel_service.domain.department.controller;

import static org.mockito.Mockito.when;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import com.jayway.jsonpath.JsonPath;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DepartmentIntegrationTests {
    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private JwtDecoder decoder;

    @Test
    void createsAndFindsDepartmentOnlyWhenCompanyExists() throws Exception {
        UUID companyId = UUID.randomUUID();
        when(decoder.decode("hr-token")).thenReturn(jwt("HR", List.of(companyId.toString())));
        String cnpj = String.format(Locale.ROOT, "%08dD00142", ThreadLocalRandom.current().nextInt(100_000_000));
        URI endpoint = URI.create("http://127.0.0.1:" + port + "/department");

        try (HttpClient client = HttpClient.newHttpClient()) {
            assertThat(create(client, endpoint, companyId, "Finance").statusCode()).isEqualTo(404);

            jdbc.update("INSERT INTO tb_company (id, cnpj, legal_name) VALUES (?, ?, ?)",
                companyId, cnpj, "Department test");

            assertThat(create(client, endpoint, companyId, " ").statusCode()).isEqualTo(400);
            var created = create(client, endpoint, companyId, "Finance");
            assertThat(created.statusCode()).isEqualTo(201);
            assertThat(created.body()).contains("Finance", companyId.toString());

            UUID departmentId = jdbc.queryForObject(
                "SELECT id FROM tb_department WHERE company_id = ? AND name = ?", UUID.class, companyId, "Finance");
            URI location = URI.create(created.headers().firstValue("Location").orElseThrow());
            assertThat(location).isEqualTo(URI.create(endpoint + "/" + departmentId));

            var found = client.send(authorized(location).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString());
            assertThat(found.statusCode()).isEqualTo(200);
            assertThat(found.body()).isEqualTo(created.body());
            URI pageUri = URI.create("http://127.0.0.1:" + port + "/department?companyId=" + companyId + "&page=0&size=1");
            var page = client.send(authorized(pageUri).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString());
            assertThat(page.statusCode()).isEqualTo(200);
            assertThat(JsonPath.<Integer>read(page.body(), "$.page.number")).isZero();
            assertThat(JsonPath.<Integer>read(page.body(), "$.page.size")).isEqualTo(1);
            assertThat(JsonPath.<java.util.List<String>>read(page.body(), "$.content[*].id"))
                .containsExactly(departmentId.toString());
            UUID emptyCompany = UUID.randomUUID();
            when(decoder.decode("hr-token")).thenReturn(jwt("HR", List.of(companyId.toString(), emptyCompany.toString())));
            URI emptyUri = URI.create("http://127.0.0.1:" + port + "/department?companyId=" + emptyCompany);
            var empty = client.send(authorized(emptyUri).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString());
            assertThat(empty.statusCode()).isEqualTo(200);
            assertThat(JsonPath.<Integer>read(empty.body(), "$.page.totalElements")).isZero();


            var missing = client.send(authorized(URI.create(endpoint + "/" + UUID.randomUUID()))
                .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.discarding());
            assertThat(missing.statusCode()).isEqualTo(404);

            URI updateUri = location;
            String updatedPayload = """
                {"name":"Updated Department"}
                """;
            var updated = put(client, updateUri, updatedPayload);
            assertThat(updated.statusCode()).isEqualTo(200);
            assertThat(updated.body()).contains("Updated Department", companyId.toString());

            assertThat(put(client, updateUri, """
                {"name":" "}
                """).statusCode()).isEqualTo(400);
            URI missingUpdateUri = URI.create("http://127.0.0.1:" + port + "/department/" + UUID.randomUUID());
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
                .doesNotContain(departmentId.toString());
            assertThat(jdbc.queryForObject("SELECT active FROM tb_department WHERE id = ?", Boolean.class, departmentId))
                .isFalse();
        } finally {
            jdbc.update("DELETE FROM tb_department WHERE company_id = ?", companyId);
            jdbc.update("DELETE FROM tb_company WHERE id = ?", companyId);
        }
    }

    private HttpResponse<String> create(HttpClient client, URI endpoint, UUID companyId, String name) throws Exception {
        var request = authorized(endpoint).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(
                "{\"companyId\":\"" + companyId + "\",\"name\":\"" + name + "\"}"))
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

    @Test
    void enforcesRoleCompanyAndDatabasePaginationWithoutMutatingDeniedRecords() throws Exception {
        UUID company = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID department = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID foreign = UUID.randomUUID();
        String prefix = String.format(Locale.ROOT, "%08d", ThreadLocalRandom.current().nextInt(100_000_000));
        when(decoder.decode("hr-token")).thenReturn(jwt("HR", List.of(company.toString())));
        when(decoder.decode("finance")).thenReturn(jwt("FINANCE", List.of(company.toString())));
        when(decoder.decode("foreign")).thenReturn(jwt("HR", List.of(other.toString())));
        when(decoder.decode("empty")).thenReturn(jwt("HR", List.of()));
        when(decoder.decode("both")).thenReturn(jwt("HR", List.of(company.toString(), other.toString())));
        when(decoder.decode("bad")).thenThrow(new BadJwtException("Invalid token"));
        try (HttpClient client = HttpClient.newHttpClient()) {
            jdbc.update("INSERT INTO tb_company (id, cnpj, legal_name) VALUES (?, ?, ?), (?, ?, ?)",
                company, prefix + "D10142", "Allowed", other, prefix + "D10242", "Other");
            jdbc.update("INSERT INTO tb_department (id, name, company_id) VALUES (?, ?, ?), (?, ?, ?), (?, ?, ?)",
                department, "A", company, second, "C", company, foreign, "B", other);
            String create = "{\"name\":\"Denied\",\"companyId\":\"" + company + "\"}";
            for (String token : new String[] {null, "bad", "finance", "foreign", "empty"}) {
                int expected = token == null || token.equals("bad") ? 401 : 403;
                assertThat(send(client, "POST", "/department", create, token).statusCode()).isEqualTo(expected);
                assertThat(send(client, "GET", "/department/" + department, null, token).statusCode()).isEqualTo(expected);
                assertThat(send(client, "PUT", "/department/" + department, "{\"name\":\"Denied\"}", token).statusCode()).isEqualTo(expected);
                assertThat(send(client, "DELETE", "/department/" + department, null, token).statusCode()).isEqualTo(expected);
            }
            for (String token : new String[] {null, "bad", "finance"}) {
                assertThat(send(client, "GET", "/department", null, token).statusCode())
                    .isEqualTo(token == null || token.equals("bad") ? 401 : 403);
            }
            assertThat(send(client, "GET", "/department?companyId=" + other, null, "hr-token").statusCode()).isEqualTo(403);
            for (int page = 0; page < 2; page++) {
                var result = send(client, "GET", "/department?size=1&sort=name&page=" + page, null, "hr-token");
                assertThat(result.statusCode()).isEqualTo(200);
                assertThat(JsonPath.<Integer>read(result.body(), "$.page.totalElements")).isEqualTo(2);
                assertThat(JsonPath.<Integer>read(result.body(), "$.page.totalPages")).isEqualTo(2);
                assertThat(JsonPath.<List<String>>read(result.body(), "$.content[*].id"))
                    .containsExactly((page == 0 ? department : second).toString());
            }
            var both = send(client, "GET", "/department?size=1", null, "both");
            assertThat(JsonPath.<Integer>read(both.body(), "$.page.totalElements")).isEqualTo(3);
            var empty = send(client, "GET", "/department", null, "empty");
            assertThat(empty.statusCode()).isEqualTo(200);
            assertThat(JsonPath.<Integer>read(empty.body(), "$.page.totalElements")).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM tb_department WHERE company_id IN (?, ?)", Integer.class, company, other)).isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT name FROM tb_department WHERE id = ?", String.class, department)).isEqualTo("A");
            assertThat(jdbc.queryForObject("SELECT active FROM tb_department WHERE id = ?", Boolean.class, department)).isTrue();
        } finally {
            jdbc.update("DELETE FROM tb_department WHERE company_id IN (?, ?)", company, other);
            jdbc.update("DELETE FROM tb_company WHERE id IN (?, ?)", company, other);
        }
    }

    private HttpResponse<String> send(HttpClient client, String method, String path, String body, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return client.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder authorized(URI uri) {
        return HttpRequest.newBuilder(uri).header("Authorization", "Bearer hr-token");
    }

    private Jwt jwt(String role, List<String> companies) {
        return Jwt.withTokenValue("test-token").header("alg", "RS256").subject("department-test")
            .claim("realm_access", Map.of("roles", List.of(role))).claim("company_ids", companies).build();
    }
}

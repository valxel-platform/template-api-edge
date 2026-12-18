package com.valxel.edge;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import com.valxel.edge.outcomes.ProductEvents;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The edge end to end: partners' tokens from a (fake) realm, a (fake) service behind it, quotas in
 * Redis (Testcontainers; needs Docker).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.edge.audience=emr-public-api",
        "app.edge.plans.tiny.per-minute=2", "app.edge.plans.tiny.per-day=100",
        "app.edge.usage-every=PT1H"})
@Testcontainers
class EdgeIntegrationTest {

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static final FakeKeycloak keycloak;
    static final HttpServer service;
    static final List<Map<String, String>> calls = new CopyOnWriteArrayList<>();

    static {
        try {
            keycloak = new FakeKeycloak();
            service = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            service.createContext("/", ex -> {
                calls.add(Map.of(
                        "path", ex.getRequestURI().getPath(),
                        "authorization", String.valueOf(ex.getRequestHeaders().getFirst("Authorization")),
                        "cookie", String.valueOf(ex.getRequestHeaders().getFirst("Cookie"))));
                FakeKeycloak.json(ex, "{\"orders\":[]}");
            });
            service.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stop() {
        keycloak.server.stop(0);
        service.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("app.edge.issuer", keycloak::issuer);
        r.add("API_URL", () -> "http://localhost:" + service.getAddress().getPort());
        r.add("management.server.port", () -> "0");
    }

    @LocalServerPort int port;
    @Autowired UsageMeter usage;

    private WebTestClient client() {
        return WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    private String token(String client, String scope, String plan) throws Exception {
        return keycloak.partnerToken("emr-public-api", client, scope, plan, 300);
    }

    @Test
    void aPartnerWithTheScopeReachesTheServiceWithItsOwnToken() throws Exception {
        String token = token("acme", "public-api", "standard");
        String body = new String(client().get().uri("/v1/orders").header("Authorization", "Bearer " + token)
                .header("Cookie", "x=1").exchange().expectStatus().isOk()
                .expectHeader().valueEquals("X-RateLimit-Limit", "600")
                .expectBody().returnResult().getResponseBody(), StandardCharsets.UTF_8);
        assertThat(body).contains("orders");
        Map<String, String> call = calls.getLast();
        assertThat(call.get("path")).isEqualTo("/api/v1/orders");
        assertThat(call.get("authorization")).isEqualTo("Bearer " + token);
        assertThat(call.get("cookie")).isEqualTo("null");
    }

    @Test
    void refusals() throws Exception {
        client().get().uri("/v1/orders").exchange().expectStatus().isUnauthorized();
        String other = keycloak.partnerToken("another-api", "acme", "public-api", null, 300);
        client().get().uri("/v1/orders").header("Authorization", "Bearer " + other).exchange().expectStatus().isUnauthorized();
        String expired = keycloak.partnerToken("emr-public-api", "acme", "public-api", null, -60);
        client().get().uri("/v1/orders").header("Authorization", "Bearer " + expired).exchange().expectStatus().isUnauthorized();
        client().get().uri("/v1/orders").header("Authorization", "Bearer " + token("acme", "openid", null))
                .exchange().expectStatus().isForbidden(); // no public-api scope
        client().get().uri("/v1/orders").header("Authorization", "Bearer " + token("acme", "public-api", "gold"))
                .exchange().expectStatus().isForbidden(); // a plan the edge doesn't know
        client().get().uri("/elsewhere").header("Authorization", "Bearer " + token("acme", "public-api", null))
                .exchange().expectStatus().isNotFound(); // no route
    }

    @Test
    void callsAndRefusalsAreCountedForTheFeatureGoalsByPlanAndReasonNeverByPartner() throws Exception {
        ProductEvents events = ProductEvents.counting();
        client().get().uri("/v1/orders").header("Authorization", "Bearer " + token("erin", "public-api", "standard"))
                .exchange().expectStatus().isOk();
        client().get().uri("/v1/orders").exchange().expectStatus().isUnauthorized();
        client().get().uri("/v1/orders").header("Authorization", "Bearer " + token("erin", "openid", null))
                .exchange().expectStatus().isForbidden();
        Thread.sleep(200); // usage is counted as the response completes, just after the client has it
        String line = String.join("", events.drain());
        assertThat(line).startsWith("valxel.events {").contains("\"api_called\":1").contains("\"api_refused\":2");
        assertThat(line).doesNotContain("erin");
        // Only on the management port: the public port has no such page.
        client().get().uri("/actuator/prometheus").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void aPlansQuotaIsPerPartnerAndSharedAcrossReplicas() throws Exception {
        String bob = token("bob", "public-api", "tiny");
        client().get().uri("/v1/orders").header("Authorization", "Bearer " + bob).exchange().expectStatus().isOk()
                .expectHeader().valueEquals("X-RateLimit-Remaining", "1");
        client().get().uri("/v1/orders").header("Authorization", "Bearer " + bob).exchange().expectStatus().isOk();
        client().get().uri("/v1/orders").header("Authorization", "Bearer " + bob).exchange()
                .expectStatus().isEqualTo(429).expectHeader().exists("Retry-After");
        client().get().uri("/v1/orders").header("Authorization", "Bearer " + token("carol", "public-api", "tiny"))
                .exchange().expectStatus().isOk(); // another partner: their own quota
    }

    @Test
    void usageIsCountedPerPartnerRouteAndStatus() throws Exception {
        String dave = token("dave", "public-api", null);
        client().get().uri("/v1/orders").header("Authorization", "Bearer " + dave).exchange().expectStatus().isOk();
        client().get().uri("/v1/orders").header("Authorization", "Bearer " + dave).exchange().expectStatus().isOk();
        List<EdgeAudit.Record> out = new CopyOnWriteArrayList<>();
        UsageMeter meter = new UsageMeter(out::add, "emr/api-edge", java.time.Clock.systemUTC());
        meter.count(new UsageMeter.Key("dave", "free", "api", "2xx"));
        meter.count(new UsageMeter.Key("dave", "free", "api", "2xx"));
        meter.count(new UsageMeter.Key("dave", "free", "api", "4xx"));
        meter.publish();
        assertThat(out).hasSize(2).allMatch(r -> r.key().equals("dave"));
        assertThat(out).anyMatch(r -> r.json().contains("\"status\":\"2xx\",\"calls\":2"));
        assertThat(out.getFirst().json()).contains("\"type\":\"valxel.api.usage.recorded.v1\"");
        meter.publish();
        assertThat(out).hasSize(2); // counted once
        usage.publish(); // the app's own meter: the calls above go out (to the log here)
    }
}

package com.valxel.edge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EdgeAuditTest {

    private final List<EdgeAudit.Record> sent = new ArrayList<>();

    private EdgeAudit audit() {
        EdgeAudit.Settings settings = new EdgeAudit.Settings("log", null, null, "emr", "staging", "phi", null);
        return new EdgeAudit(sent::add, settings, "emr-api-edge",
                Clock.fixed(Instant.parse("2026-11-09T10:00:00Z"), ZoneOffset.UTC), () -> {});
    }

    @Test
    void refusalsAreRecordedByClientAndRouteNeverByUrlOrToken() {
        EdgeAudit audit = audit();
        audit.refused("acme", "over quota", "GET", "api");
        audit.refused("", "no valid token", "POST", "");
        assertThat(sent).hasSize(2);
        assertThat(sent.get(0).key()).isEqualTo("api/acme");
        assertThat(sent.get(0).json())
                .contains("\"type\":\"valxel.audit.v1\"", "\"action\":\"api.refused\"", "\"outcome\":\"denied\"",
                        "\"id\":\"acme\"", "\"type\":\"service\"", "\"data_class\":\"phi\"",
                        "\"source\":\"emr/emr-api-edge\"", "\"route\":\"api\"", "\"reason\":\"over quota\"");
        assertThat(sent.get(1).key()).isEqualTo("api/anonymous");
    }

    @Test
    void anUnavailableAuditTrailNeverBlocksTheApi() {
        EdgeAudit broken = new EdgeAudit(r -> {
            throw new IllegalStateException("kafka down");
        }, new EdgeAudit.Settings(null, null, null, null, null, null, null), "edge", Clock.systemUTC(), () -> {});
        broken.refused("acme", "missing scope", "GET", "api"); // no exception
    }

    @Test
    void phiAndPaymentsNeverTalkToKafkaInPlainText() {
        assertThatThrownBy(() -> EdgeAudit.create(
                        new EdgeAudit.Settings("kafka", "127.0.0.1:9", null, null, null, "phi", null), "edge"))
                .hasMessageContaining("must use TLS");
        EdgeAudit.requireEncryption(Map.of("security.protocol", "SASL_SSL"), "payments");
    }

    @Test
    void jsonIsEscaped() {
        assertThat(EdgeAudit.json(Map.of("a", "q\"\\\n\u0001"))).isEqualTo("{\"a\":\"q\\\"\\\\\\n\\u0001\"}");
        assertThat(EdgeAudit.json(List.of("x", true, 3L))).isEqualTo("[\"x\",true,3]");
    }

    @Test
    void aDeployedEdgeUsesTlsToRedis() {
        assertThatThrownBy(() -> DeployedRedis.check("redis://redis:6379", "production"))
                .hasMessageContaining("rediss://");
        DeployedRedis.check("rediss://:secret@redis:6380", "production");
        DeployedRedis.check("redis://localhost:6379", "local");
        DeployedRedis.check("redis://localhost:6379", null);
    }
}

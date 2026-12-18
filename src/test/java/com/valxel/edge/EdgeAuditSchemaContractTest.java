package com.valxel.edge;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The refusal audit events this edge builds, written to build/audit-events/events.jsonl for CI to
 * check against the shared contract: contracts/audit/valxel.audit.v1.schema.json, a byte-identical
 * copy of ss-audit-sink's schema (.github/scripts/check_audit_events.py; the Valxel SDLC checks
 * daily that the copy is still the sink's). Update the copy from the sink; never edit it here.
 */
class EdgeAuditSchemaContractTest {

    @Test
    void theEventsThisEdgeBuildsAreWrittenForTheSchemaCheck() throws IOException {
        List<EdgeAudit.Record> sent = new ArrayList<>();
        EdgeAudit.Settings settings = new EdgeAudit.Settings("log", null, null, "acme", "test", "phi", null);
        EdgeAudit audit = new EdgeAudit(sent::add, settings, "acme-api-edge", Clock.systemUTC(), () -> {});
        audit.refused("acme", "over quota", "GET", "api");
        audit.refused("", "no valid token", "POST", "");

        Path out = Path.of("build", "audit-events", "events.jsonl");
        Files.createDirectories(out.getParent());
        Files.writeString(out, sent.stream().map(EdgeAudit.Record::json).collect(Collectors.joining("\n")) + "\n");
        assertThat(sent).hasSize(3);
    }
}

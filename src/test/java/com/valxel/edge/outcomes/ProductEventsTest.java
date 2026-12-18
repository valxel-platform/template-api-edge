package com.valxel.edge.outcomes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ProductEventsTest {

    @AfterEach
    void reset() {
        ProductEvents.counting();
    }

    @Test
    void eventsAreCountedIntoOneSummaryLineAMinute() {
        ProductEvents events = ProductEvents.counting();
        ProductEvents.record("checkin_completed");
        ProductEvents.record("checkin_completed", Map.of("visit_type", "follow_up"));
        ProductEvents.record("kiosk.abandoned");
        // The SDLC tool reads exactly this: the marker, then a JSON object of counts.
        assertThat(events.drain()).containsExactly(
                ProductEvents.MARKER + " {\"checkin_completed\":2,\"kiosk.abandoned\":1}");
        assertThat(events.drain()).isEmpty(); // counts start again; nothing happened, no line
    }

    @Test
    void theCounterCarriesTheEventAndItsCategories() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        try (ProductEvents ignored = ProductEvents.reporting(meters)) {
            ProductEvents.record("checkin_completed", Map.of("visit_type", "follow_up"));
            ProductEvents.record("checkin_completed", Map.of("visit_type", "follow_up"));
            ProductEvents.record("checkin_completed");
            assertThat(meters.get(ProductEvents.METER).tag("event", "checkin_completed").tag("visit_type", "follow_up")
                    .counter().count()).isEqualTo(2.0);
            assertThat(meters.get(ProductEvents.METER).tags("event", "checkin_completed").counters()
                    .stream().mapToDouble(c -> c.count()).sum()).isEqualTo(3.0);
        }
    }

    @Test
    void namesAreLowercaseWordsAndAttributesNeverReachAPerson() {
        assertThatThrownBy(() -> ProductEvents.record("CheckinCompleted")).hasMessageContaining("lowercase");
        assertThatThrownBy(() -> ProductEvents.record("checkin completed")).isInstanceOf(IllegalArgumentException.class);
        for (String attribute : new String[] {"email", "patient_id", "first_name", "user_id", "patient_email",
                "account_number", "patient_name"}) {
            assertThatThrownBy(() -> ProductEvents.record("checkin_completed", Map.of(attribute, "x")))
                    .as(attribute).hasMessageContaining("person");
        }
        ProductEvents.record("checkin_completed", Map.of("clinic_name", "north", "visit_type", "new", "plan", "basic"));
        assertThatThrownBy(() -> ProductEvents.record("checkin_completed", Map.of("event", "x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ProductEvents.record("checkin_completed", Map.of("note", "x".repeat(65))))
                .hasMessageContaining("short category");
    }

}

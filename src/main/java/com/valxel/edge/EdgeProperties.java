package com.valxel.edge;

import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The edge's settings (app.edge.*).
 *
 * @param issuer the product's Keycloak realm, which issues partners' tokens (client credentials)
 * @param audience the public API's client in that realm: a token must be issued for it
 * @param planClaim the token claim naming the partner's plan (a Keycloak client attribute, mapped)
 * @param defaultPlan the plan of a partner whose token names none
 * @param plans each plan's quota: calls per minute and per day, per partner client
 * @param usageTopic where usage goes for billing, once a minute (valxel.api.usage.recorded.v1)
 * @param usageEvery how often usage is published
 */
@ConfigurationProperties("app.edge")
public record EdgeProperties(String issuer, String audience, String planClaim, String defaultPlan,
        Map<String, Plan> plans, String usageTopic, Duration usageEvery) {

    /** A plan's quota. Zero means none of that kind. */
    public record Plan(long perMinute, long perDay) {}

    public EdgeProperties {
        issuer = issuer == null ? "" : issuer.strip();
        audience = audience == null ? "" : audience.strip();
        planClaim = planClaim == null || planClaim.isBlank() ? "plan" : planClaim;
        defaultPlan = defaultPlan == null || defaultPlan.isBlank() ? "free" : defaultPlan;
        plans = plans == null ? Map.of() : Map.copyOf(plans);
        usageTopic = usageTopic == null || usageTopic.isBlank() ? "local.template-api-edge.usage.v1" : usageTopic;
        usageEvery = usageEvery == null ? Duration.ofMinutes(1) : usageEvery;
    }

    /** The partner's plan, or the default one; a plan not configured gets nothing (403). */
    public Plan plan(String name) {
        return plans.get(name == null || name.isBlank() ? defaultPlan : name);
    }
}

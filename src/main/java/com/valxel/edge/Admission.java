package com.valxel.edge;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * What a partner's call must pass before it reaches a service, after its token is checked:
 *
 * <ol>
 *   <li>the route's scope: each route names in its metadata the scope its calls need (a Keycloak
 *       client scope granted to the partner); a route that names none refuses everyone (403);
 *   <li>the partner's plan (the token's plan claim, else app.edge.default-plan); a plan the edge
 *       doesn't know refuses (403);
 *   <li>the plan's quota (429, with Retry-After). Calls let through carry X-RateLimit-Limit and
 *       X-RateLimit-Remaining for the minute.
 * </ol>
 * Every refusal is on record (EdgeAudit). The partner's token then goes on to the service as it is,
 * which checks it again and applies its own permissions.
 */
public class Admission implements GlobalFilter, Ordered {

    static final String CLIENT = "valxel.edge.client";
    static final String PLAN = "valxel.edge.plan";

    private final EdgeProperties props;
    private final Quota quota;
    private final EdgeAudit audit;
    private final Clock clock;

    public Admission(EdgeProperties props, Quota quota, EdgeAudit audit, Clock clock) {
        this.props = props;
        this.quota = quota;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 100; // after UsageMeter, before routing to the service
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Route route = exchange.getAttribute(GATEWAY_ROUTE_ATTR);
        String routeId = route == null ? "" : route.getId();
        return ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .filter(JwtAuthenticationToken.class::isInstance)
                .map(auth -> Optional.of(((JwtAuthenticationToken) auth).getToken()))
                // Decide on the token first: admit() completes empty, so a switchIfEmpty after it would
                // refuse every call it had already let through.
                .defaultIfEmpty(Optional.empty())
                .flatMap(jwt -> jwt.isPresent()
                        ? admit(exchange, chain, route, routeId, jwt.get())
                        : refuse(exchange, HttpStatus.FORBIDDEN, "", "no partner token", routeId));
    }

    private Mono<Void> admit(ServerWebExchange exchange, GatewayFilterChain chain, Route route, String routeId, Jwt jwt) {
        String client = client(jwt);
        Object scope = route == null ? null : route.getMetadata().get("scope");
        if (scope == null || !scopes(jwt).contains(scope.toString())) {
            return refuse(exchange, HttpStatus.FORBIDDEN, client, "missing scope", routeId);
        }
        String planName = jwt.getClaimAsString(props.planClaim());
        EdgeProperties.Plan plan = props.plan(planName);
        if (plan == null) {
            return refuse(exchange, HttpStatus.FORBIDDEN, client, "unknown plan", routeId);
        }
        String planId = planName == null || planName.isBlank() ? props.defaultPlan() : planName;
        exchange.getAttributes().put(CLIENT, client);
        exchange.getAttributes().put(PLAN, planId);
        return quota.admit(client, plan, Instant.now(clock)).flatMap(d -> {
            var headers = exchange.getResponse().getHeaders();
            if (plan.perMinute() > 0) {
                headers.set("X-RateLimit-Limit", String.valueOf(plan.perMinute()));
                headers.set("X-RateLimit-Remaining", String.valueOf(Math.max(d.remaining(), 0)));
            }
            if (!d.allowed()) {
                headers.set("Retry-After", String.valueOf(d.retryAfterSeconds()));
                return refuse(exchange, HttpStatus.TOO_MANY_REQUESTS, client, "over quota", routeId);
            }
            return chain.filter(exchange);
        });
    }

    private Mono<Void> refuse(ServerWebExchange exchange, HttpStatus status, String client, String reason, String routeId) {
        audit.refused(client, reason, exchange.getRequest().getMethod().name(), routeId);
        exchange.getResponse().setStatusCode(status);
        return exchange.getResponse().setComplete();
    }

    /** The partner's client: the token's azp (client credentials), else its subject. */
    static String client(Jwt jwt) {
        String azp = jwt.getClaimAsString("azp");
        return azp == null || azp.isBlank() ? jwt.getSubject() : azp;
    }

    static List<String> scopes(Jwt jwt) {
        String scope = jwt.getClaimAsString("scope");
        return scope == null ? List.of() : Arrays.asList(scope.split(" "));
    }
}

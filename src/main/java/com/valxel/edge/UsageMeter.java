package com.valxel.edge;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;

import com.valxel.edge.outcomes.ProductEvents;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatusCode;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Usage for billing: each partner client's calls, per plan, route and status class (2xx, 4xx, 5xx),
 * counted in memory and published once a period (app.edge.usage-every) as one
 * {@code valxel.api.usage.recorded.v1} CloudEvent per count, keyed by client, to app.edge.usage-topic.
 * Ids and counts only. Refused calls count too (as 4xx), so a partner's 429s show.
 *
 * <p>shortcut: a replica that dies loses its counts since the last publish (a period at most); bill
 * from these plus a reconciliation against the services' own records if that matters.
 */
public class UsageMeter implements GlobalFilter, Ordered {

    public static final String EVENT_TYPE = "valxel.api.usage.recorded.v1";

    record Key(String client, String plan, String route, String status) {}

    private final ConcurrentHashMap<Key, LongAdder> counts = new ConcurrentHashMap<>();
    private final Consumer<EdgeAudit.Record> sink;
    private final String source;
    private final Clock clock;
    private volatile Instant since;

    public UsageMeter(Consumer<EdgeAudit.Record> sink, String source, Clock clock) {
        this.sink = sink;
        this.source = source;
        this.clock = clock;
        this.since = Instant.now(clock);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE; // outermost: sees every call's final status
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        return chain.filter(exchange).doFinally(signal -> {
            String client = exchange.getAttribute(Admission.CLIENT);
            if (client == null) {
                return; // refused before Admission knew the caller: not a partner's usage
            }
            Route route = exchange.getAttribute(GATEWAY_ROUTE_ATTR);
            HttpStatusCode status = exchange.getResponse().getStatusCode();
            String plan = exchange.getAttribute(Admission.PLAN);
            String statusClass = status == null ? "5xx" : (status.value() / 100) + "xx";
            count(new Key(client, plan == null ? "" : plan, route == null ? "" : route.getId(), statusClass));
            // The goal-level count (plans and outcomes, never partners); billing reads the usage records.
            ProductEvents.record("api_called", Map.of("plan", plan == null ? "" : plan, "status_class", statusClass));
        });
    }

    void count(Key key) {
        counts.computeIfAbsent(key, k -> new LongAdder()).increment();
    }

    /** Publishes what's been counted since the last time, and starts again. */
    @Scheduled(fixedDelayString = "${app.edge.usage-every:PT1M}")
    public void publish() {
        Instant from = since;
        Instant to = Instant.now(clock);
        since = to;
        for (Key key : counts.keySet()) {
            LongAdder n = counts.remove(key);
            long calls = n == null ? 0 : n.sum();
            if (calls == 0) {
                continue;
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("client", key.client());
            data.put("plan", key.plan());
            data.put("route", key.route());
            data.put("status", key.status());
            data.put("calls", calls);
            data.put("from", from.toString());
            data.put("to", to.toString());
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("specversion", "1.0");
            event.put("id", UUID.randomUUID().toString());
            event.put("source", source);
            event.put("type", EVENT_TYPE);
            event.put("time", to.toString());
            event.put("datacontenttype", "application/json");
            event.put("data", data);
            sink.accept(new EdgeAudit.Record(key.client(), EdgeAudit.json(event)));
        }
    }
}

package com.valxel.edge;

import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import reactor.core.publisher.Mono;

/**
 * Each partner client's calls this minute and today, counted in Redis (so every replica shares them):
 * fixed windows, one key each, gone when their window is. If Redis can't be reached the call goes
 * through, logged: a quota protects capacity, it isn't access control (the token and scope are).
 */
public class Quota {

    private static final Logger log = LoggerFactory.getLogger(Quota.class);

    /** Whether the call may go, and when to try again if not. {@code remaining} is this minute's. */
    public record Decision(boolean allowed, long remaining, long retryAfterSeconds) {}

    private final ReactiveStringRedisTemplate redis;

    public Quota(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
    }

    public Mono<Decision> admit(String client, EdgeProperties.Plan plan, Instant now) {
        long second = now.getEpochSecond();
        Mono<Long> minute = plan.perMinute() > 0
                ? count("edge:quota:" + client + ":m:" + second / 60, Duration.ofMinutes(2)) : Mono.just(0L);
        Mono<Long> day = plan.perDay() > 0
                ? count("edge:quota:" + client + ":d:" + second / 86_400, Duration.ofDays(2)) : Mono.just(0L);
        return Mono.zip(minute, day).map(t -> {
            if (plan.perMinute() > 0 && t.getT1() > plan.perMinute()) {
                return new Decision(false, 0, 60 - second % 60);
            }
            if (plan.perDay() > 0 && t.getT2() > plan.perDay()) {
                return new Decision(false, 0, 86_400 - second % 86_400);
            }
            return new Decision(true, plan.perMinute() > 0 ? plan.perMinute() - t.getT1() : -1, 0);
        }).onErrorResume(e -> {
            log.warn("quota not counted, Redis unavailable: {}", e.getClass().getSimpleName());
            return Mono.just(new Decision(true, -1, 0));
        });
    }

    private Mono<Long> count(String key, Duration keep) {
        return redis.opsForValue().increment(key)
                .flatMap(n -> n == 1 ? redis.expire(key, keep).thenReturn(n) : Mono.just(n));
    }
}

package com.valxel.edge;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.function.Consumer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The edge's parts: audit, quota, admission and usage, wired to the product's Kafka and Redis. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({EdgeProperties.class, EdgeAudit.Settings.class})
@EnableScheduling
public class EdgeConfig {

    private static final Logger usageLog = LoggerFactory.getLogger("usage");

    @Bean(destroyMethod = "close")
    EdgeAudit edgeAudit(EdgeAudit.Settings settings, @Value("${spring.application.name}") String service) {
        return EdgeAudit.create(settings, service);
    }

    @Bean
    Admission admission(EdgeProperties props, ReactiveStringRedisTemplate redis, EdgeAudit audit) {
        return new Admission(props, new Quota(redis), audit, Clock.systemUTC());
    }

    /** Usage goes where the audit trail goes (app.audit.sink): Kafka when deployed, the log locally. */
    @Bean
    UsageMeter usageMeter(EdgeAudit.Settings settings, EdgeProperties props,
            @Value("${spring.application.name}") String service) {
        Consumer<EdgeAudit.Record> sink;
        if ("kafka".equals(settings.sink())) {
            Producer<String, byte[]> producer = EdgeAudit.producer(settings, "usage");
            sink = r -> producer.send(new ProducerRecord<>(props.usageTopic(), r.key(), r.json().getBytes(StandardCharsets.UTF_8)),
                    (meta, error) -> {
                        if (error != null) {
                            usageLog.error("usage record dropped ({}): {}", error.getClass().getSimpleName(), r.key());
                        }
                    });
        } else {
            sink = r -> usageLog.info(r.json());
        }
        String source = settings.product().isBlank() ? service : settings.product() + "/" + service;
        return new UsageMeter(sink, source, Clock.systemUTC());
    }
}

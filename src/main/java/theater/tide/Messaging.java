package theater.tide;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.kafka.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.backoff.FixedBackOff;
import theater.tide.Models.Outbox;
import theater.tide.Models.Reservation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

@Component
class Messaging {
    static final String ORDERS = "tide.orders.v1";
    static final String ORDER_DLT = "tide.orders.v1.DLT";
    static final String CACHE = "tide.catalog.invalidate.v1";
    private static final Logger LOG = LoggerFactory.getLogger(Messaging.class);

    private final StringRedisTemplate redis;
    private final KafkaTemplate<String, String> kafka;
    private final JdbcTemplate jdbc;
    private final OrderLedger ledger;
    private final SessionCache cache;
    private final ObjectMapper json;
    private final MeterRegistry metrics;

    Messaging(StringRedisTemplate redis, KafkaTemplate<String, String> kafka, JdbcTemplate jdbc,
              OrderLedger ledger, SessionCache cache, ObjectMapper json, MeterRegistry metrics) {
        this.redis = redis;
        this.kafka = kafka;
        this.jdbc = jdbc;
        this.ledger = ledger;
        this.cache = cache;
        this.json = json;
        this.metrics = metrics;
    }

    record Sent(String id, Future<?> acknowledgement) {}

    @Scheduled(fixedDelay = 150)
    public void publishReservations() throws Exception {
        var pending = redis.<String, String>opsForHash();
        List<Map.Entry<String, String>> batch = new ArrayList<>();
        try (var cursor = pending.scan(Booking.BACKLOG, ScanOptions.scanOptions().count(128).build())) {
            while (batch.size() < 128 && cursor.hasNext()) batch.add(cursor.next());
        }
        List<Sent> sent = new ArrayList<>();
        for (var entry : batch) {
            sent.add(new Sent(entry.getKey(), kafka.send(ORDERS, entry.getKey(), entry.getValue())));
        }
        for (Sent item : sent) {
            item.acknowledgement().get(12, TimeUnit.SECONDS);
            pending.delete(Booking.BACKLOG, item.id());
        }
    }

    @KafkaListener(topics = ORDERS, groupId = "tide-orders-v1", containerFactory = "ordersFactory")
    public void createOrder(String payload) throws JsonProcessingException {
        settle(payload, false);
    }

    @KafkaListener(topics = ORDER_DLT, groupId = "tide-release-v1")
    public void releaseFailed(String payload) throws JsonProcessingException {
        settle(payload, true);
    }

    private void settle(String payload, boolean deadLetter) throws JsonProcessingException {
        Booking.Event event = json.readValue(payload, Booking.Event.class);
        Reservation order = event.reservation();
        try (var trace = MDC.putCloseable("traceId", event.traceId())) {
            var result = ledger.settle(order, deadLetter);
            if (result == OrderLedger.Result.FAILED || result == OrderLedger.Result.ALREADY_FAILED) {
                redis.execute(Scripts.RELEASE, List.of(ShowCatalog.stockKey(order.tierId()),
                        Booking.buyersKey(order.sessionId())), order.buyer(), order.id());
            }
            metrics.counter("tide.orders.processed", "result", result.name()).increment();
            LOG.info("Order {} settled with {}", order.id(), result);
        }
    }

    @Scheduled(fixedDelay = 500)
    public void invalidateCommittedChanges() {
        List<Outbox> pending = jdbc.query("""
                SELECT id,session_id FROM cache_outbox WHERE next_attempt_at <= CURRENT_TIMESTAMP(3)
                ORDER BY next_attempt_at LIMIT 128
                """, (rs, row) -> new Outbox(rs.getString("id"), rs.getLong("session_id")));
        var invalidated = new HashSet<Long>();
        for (Outbox entry : pending) {
            try {
                if (!invalidated.contains(entry.sessionId())) {
                    cache.invalidate(entry.sessionId());
                    invalidated.add(entry.sessionId());
                }
                removeOutbox(entry);
            } catch (RuntimeException error) {
                metrics.counter("tide.cache.compensation", "result", "scheduled").increment();
                LOG.warn("Cache invalidation deferred for session {}", entry.sessionId(), error);
                try {
                    kafka.send(CACHE, Long.toString(entry.sessionId()), json.writeValueAsString(entry))
                            .get(12, TimeUnit.SECONDS);
                    jdbc.update("UPDATE cache_outbox SET next_attempt_at=CURRENT_TIMESTAMP(3)+INTERVAL 10 SECOND WHERE id=?",
                            entry.id());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception delivery) {
                    LOG.warn("Cache compensation remains in MySQL outbox", delivery);
                    return;
                }
            }
        }
    }

    @KafkaListener(topics = CACHE, groupId = "tide-cache-v1")
    public void retryInvalidation(String payload) throws JsonProcessingException {
        invalidate(json.readValue(payload, Outbox.class));
        metrics.counter("tide.cache.compensation", "result", "completed").increment();
    }

    private void invalidate(Outbox entry) {
        cache.invalidate(entry.sessionId());
        removeOutbox(entry);
    }

    private void removeOutbox(Outbox entry) {
        jdbc.update("DELETE FROM cache_outbox WHERE id=?", entry.id());
    }

    long backlog() {
        return redis.opsForHash().size(Booking.BACKLOG);
    }
}

@Configuration
class KafkaConfiguration {
    @Bean
    KafkaAdmin.NewTopics tideTopics() {
        return new KafkaAdmin.NewTopics(topic(Messaging.ORDERS), topic(Messaging.ORDER_DLT), topic(Messaging.CACHE));
    }

    private NewTopic topic(String name) {
        return TopicBuilder.name(name).partitions(3).replicas(1).build();
    }

    @Bean
    DefaultErrorHandler durableRetry() {
        return new DefaultErrorHandler(new FixedBackOff(2000, FixedBackOff.UNLIMITED_ATTEMPTS));
    }

    @Bean
    ConcurrentKafkaListenerContainerFactory<Object, Object> ordersFactory(
            ConcurrentKafkaListenerContainerFactoryConfigurer configurer,
            ConsumerFactory<Object, Object> consumers, KafkaTemplate<String, String> kafka) {
        var factory = new ConcurrentKafkaListenerContainerFactory<Object, Object>();
        configurer.configure(factory, consumers);
        var recoverer = new DeadLetterPublishingRecoverer(kafka,
                (record, error) -> new TopicPartition(Messaging.ORDER_DLT, record.partition()));
        recoverer.setFailIfSendResultIsError(true);
        factory.setCommonErrorHandler(new DefaultErrorHandler(recoverer, new FixedBackOff(1000, 3)));
        factory.setConcurrency(3);
        return factory;
    }
}

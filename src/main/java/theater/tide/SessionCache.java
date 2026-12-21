package theater.tide;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import theater.tide.Models.Session;
import theater.tide.Models.Tier;
import theater.tide.persistence.SessionMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;

@Service
class SessionCache {
    static final String CHANNEL = "tide:catalog:invalidated";
    private final Cache<Long, Entry> local = Caffeine.newBuilder()
            .maximumSize(1000).expireAfterWrite(Duration.ofSeconds(3)).build();
    private final Set<Long> refreshing = ConcurrentHashMap.newKeySet();
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final JdbcTemplate jdbc;
    private final SessionMapper sessions;
    private final Executor executor;
    private final MeterRegistry metrics;

    SessionCache(StringRedisTemplate redis, ObjectMapper json, JdbcTemplate jdbc, SessionMapper sessions,
                 @Qualifier("cacheRebuildExecutor") Executor executor, MeterRegistry metrics) {
        this.redis = redis;
        this.json = json;
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.executor = executor;
        this.metrics = metrics;
    }

    record Snapshot(Session session, List<Tier> tiers) {}
    record Entry(long refreshAfter, Snapshot snapshot) {}

    Snapshot read(long id) {
        Entry entry = local.getIfPresent(id);
        if (entry == null) {
            entry = local.get(id, this::load);
        } else {
            count("local");
        }
        if (entry.snapshot().session() == null) count("negative");
        if (entry.refreshAfter() <= System.currentTimeMillis()) {
            count("stale");
            refresh(id);
        }
        return entry.snapshot();
    }

    private Entry load(long id) {
        for (int attempt = 0; attempt < 24; attempt++) {
            Entry cached = remote(id);
            if (cached != null) {
                count("redis");
                return cached;
            }
            Entry rebuilt = rebuild(id, false);
            if (rebuilt != null) return rebuilt;
            try {
                Thread.sleep(25);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new ApiError(503, "CACHE_REBUILDING", "场次资料正在更新，请稍后重试。", 1);
    }

    void invalidate(long id) {
        // Delete the lease along with the data to fence any in-progress cache fill.
        redis.delete(List.of(key(id), lock(id)));
        local.invalidate(id);
        redis.convertAndSend(CHANNEL, Long.toString(id));
    }

    void invalidateLocal(long id) {
        local.invalidate(id);
    }

    private void refresh(long id) {
        if (!refreshing.add(id)) return;
        try {
            executor.execute(() -> {
                try {
                    rebuild(id, true);
                } catch (RuntimeException error) {
                    count("refresh_error");
                    org.slf4j.LoggerFactory.getLogger(SessionCache.class).warn("Catalog refresh failed for {}", id, error);
                } finally {
                    refreshing.remove(id);
                }
            });
        } catch (RejectedExecutionException full) {
            refreshing.remove(id);
            count("refresh_rejected");
        }
    }

    private Entry rebuild(long id, boolean stale) {
        String token = UUID.randomUUID().toString();
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(lock(id), token, Duration.ofSeconds(8)))) {
            return null;
        }
        try {
            Entry current = remote(id);
            if (current != null && (!stale || current.refreshAfter() > System.currentTimeMillis())) return current;
            count("database");
            Session session = sessions.selectById(id);
            List<Tier> tiers = session == null ? List.of() : jdbc.query("""
                    SELECT id,name,price,capacity,stock FROM ticket_tier WHERE session_id=? ORDER BY id
                    """, (rs, row) -> new Tier(rs.getLong("id"), rs.getString("name"), rs.getBigDecimal("price"),
                    rs.getInt("capacity"), rs.getInt("stock")), id);
            Entry entry = new Entry(System.currentTimeMillis() + (session == null ? 12_000 : 30_000),
                    new Snapshot(session, tiers));
            long ttl = session == null ? 15_000 : ThreadLocalRandom.current().nextLong(90_000, 111_000);
            Long written = redis.execute(Scripts.CACHE_WRITE, List.of(lock(id), key(id)),
                    token, Long.toString(ttl), json.writeValueAsString(entry));
            if (!Long.valueOf(1).equals(written)) return null;
            if (stale) local.put(id, entry);
            return entry;
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Cannot serialize catalog entry", error);
        } finally {
            redis.execute(Scripts.UNLOCK, List.of(lock(id)), token);
        }
    }

    private Entry remote(long id) {
        String value = redis.opsForValue().get(key(id));
        if (value == null) return null;
        try {
            return json.readValue(value, Entry.class);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Cannot deserialize catalog entry", error);
        }
    }

    private void count(String path) {
        metrics.counter("tide.cache.reads", "path", path).increment();
    }

    private String key(long id) { return "tide:catalog:{" + id + "}:value"; }
    private String lock(long id) { return "tide:catalog:{" + id + "}:lock"; }
}

@Configuration
class CacheConfiguration {
    @Bean
    ThreadPoolTaskExecutor cacheRebuildExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(32);
        executor.setThreadNamePrefix("catalog-refresh-");
        return executor;
    }

    @Bean
    RedisMessageListenerContainer cacheInvalidations(RedisConnectionFactory connection, SessionCache cache) {
        var listener = new RedisMessageListenerContainer();
        listener.setConnectionFactory(connection);
        listener.addMessageListener((message, pattern) ->
                cache.invalidateLocal(Long.parseLong(new String(message.getBody(), StandardCharsets.UTF_8))),
                new ChannelTopic(SessionCache.CHANNEL));
        return listener;
    }
}

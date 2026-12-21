package theater.tide;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import theater.tide.Models.Reservation;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureObservability
@EnabledIfEnvironmentVariable(named = "TIDE_INTEGRATION", matches = "true")
class TideStackTest {
    private static final long SESSION = System.currentTimeMillis() * 100;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5)).build();

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @MockitoSpyBean OrderLedger ledger;
    @MockitoSpyBean SessionCache cache;

    @Test
    void realStackReservesOnceSettlesAndLimits() throws Exception {
        long session = SESSION + 1;
        long tier = session * 10;
        fixture(session, tier, 20);
        assertThat(get("/api/shows?q=fixture-" + session, null).json().size()).isEqualTo(1);
        String holdout = login("both-" + session);
        List<CompletableFuture<Reply>> repeated = IntStream.range(0, 5)
                .mapToObj(i -> send("POST", "/api/shows/" + session + "/grab",
                        "{\"tierId\":" + (tier + i % 2) + "}", holdout)).toList();
        var duplicateResults = repeated.stream().map(CompletableFuture::join).toList();
        assertThat(duplicateResults.stream().filter(r -> r.code() == 202).count()).isEqualTo(1);
        assertThat(duplicateResults.stream().map(r -> r.json().get("orderId").asText()).distinct()).hasSize(1);
        String orderId = duplicateResults.getFirst().json().get("orderId").asText();
        Reply limited = grab(session, tier, holdout);
        assertThat(limited.code()).isEqualTo(429);
        assertThat(limited.response().headers().firstValue("Retry-After")).isPresent();

        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < 60; i++) tokens.add(login("rush-" + session + "-" + i));
        long start = System.nanoTime();
        var batch = tokens.stream().map(token -> send("POST", "/api/shows/" + session + "/grab",
                "{\"tierId\":" + tier + "}", token)).toList();
        var replies = batch.stream().map(CompletableFuture::join).toList();
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        assertThat(replies.stream().filter(r -> r.code() != 202 && r.code() != 409)
                .map(r -> r.response().body())).isEmpty();
        long accepted = replies.stream().filter(r -> r.code() == 202).count();
        long heldTier = jdbc.queryForObject("SELECT tier_id FROM ticket_order WHERE id=?", Long.class,
                awaitConfirmed(holdout, orderId).json().get("id").asText());
        assertThat(accepted).isEqualTo(heldTier == tier ? 19 : 20);
        eventually(() -> count(session) == accepted + 1);
        assertThat(jdbc.queryForObject("SELECT stock FROM ticket_tier WHERE id=?", Integer.class, tier)).isZero();
        assertThat(redis.opsForValue().get(ShowCatalog.stockKey(tier))).isEqualTo("0");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(DISTINCT buyer) FROM ticket_order WHERE session_id=? AND status='CONFIRMED'
                """, Integer.class, session)).isEqualTo((int) accepted + 1);
        assertThat(get("/api/orders/" + orderId, tokens.getFirst()).code()).isEqualTo(404);
        List<Long> ms = replies.stream().map(Reply::ms).sorted().toList();
        System.out.printf("STACK_BURST requests=60 accepted=%d soldOut=%d elapsedMs=%d p99Ms=%d settled=%d%n",
                accepted, 60 - accepted, elapsed, ms.get((int) Math.ceil(ms.size() * .99) - 1), count(session));
    }

    @Test
    void checksCachePathsAndKafkaInvalidationCompensation() throws Exception {
        long session = SESSION + 2;
        long tier = session * 10;
        fixture(session, tier, 3);
        String key = "tide:catalog:{" + session + "}:value";
        String path = "/api/shows/" + session;
        assertThat(get(path, null).code()).isEqualTo(200);
        assertThat(get(path, null).code()).isEqualTo(200);
        cache.invalidateLocal(session);
        assertThat(get(path, null).code()).isEqualTo(200);
        ObjectNode stale = (ObjectNode) json.readTree(redis.opsForValue().get(key));
        stale.put("refreshAfter", 0);
        redis.opsForValue().set(key, stale.toString(), Duration.ofSeconds(90));
        cache.invalidateLocal(session);
        assertThat(get(path, null).code()).isEqualTo(200);
        eventually(() -> !redis.opsForValue().get(key).contains("\"refreshAfter\":0"));
        assertThat(get("/api/shows/" + (session + 40), null).code()).isEqualTo(404);
        assertThat(get("/api/shows/" + (session + 40), null).code()).isEqualTo(404);

        doThrow(new TransientDataAccessResourceException("planned cache delete failure"))
                .doCallRealMethod().when(cache).invalidate(session);
        String token = login("cache-" + session);
        String orderId = grab(session, tier, token).json().get("orderId").asText();
        awaitConfirmed(token, orderId);
        eventually(() -> get("/actuator/prometheus", null).response().body()
                .contains("tide_cache_compensation_total{result=\"completed\"} 1.0"));
        assertThat(redis.hasKey(key)).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cache_outbox WHERE id=?", Integer.class, orderId)).isZero();
        String metrics = get("/actuator/prometheus", null).response().body();
        for (String tag : List.of("database", "local", "redis", "stale", "negative")) {
            assertThat(metrics).contains("tide_cache_reads_total{path=\"" + tag + "\"}");
        }
    }

    @Test
    void brokerRetriesThenDeadLetterCompensatesExactlyOnce() throws Exception {
        long session = SESSION + 3;
        long tier = session * 10;
        fixture(session, tier, 2);
        String buyer = "dlt-" + session;
        doThrow(new TransientDataAccessResourceException("planned order writer failure"))
                .when(ledger).settle(argThat(order -> order != null && order.buyer().equals(buyer)), eq(false));
        String token = login(buyer);
        String id = grab(session, tier, token).json().get("orderId").asText();
        eventually(() -> "FAILED".equals(get("/api/orders/" + id, token).json().path("status").asText())
                && "2".equals(redis.opsForValue().get(ShowCatalog.stockKey(tier))));
        ArgumentMatcherForOrder matcher = new ArgumentMatcherForOrder(id);
        verify(ledger, times(4)).settle(argThat(matcher::matches), eq(false));
        verify(ledger, atLeastOnce()).settle(argThat(matcher::matches), eq(true));
        assertThat(count(session)).isZero();
        assertThat(redis.<String, String>opsForHash().get(Booking.buyersKey(session), buyer)).isNull();
    }

    private record ArgumentMatcherForOrder(String id) {
        boolean matches(Reservation order) { return order != null && id.equals(order.id()); }
    }

    private void fixture(long session, long tier, int stock) {
        jdbc.update("""
                INSERT INTO show_session VALUES(?,?,'测试','测试剧场','集成测试','letter',
                UTC_TIMESTAMP()+INTERVAL 1 DAY,UTC_TIMESTAMP()-INTERVAL 1 DAY,UTC_TIMESTAMP()+INTERVAL 1 DAY)
                """, session, "fixture-" + session);
        jdbc.update("INSERT INTO ticket_tier VALUES(?,?,'测试票',10,?,?),(?,?,'第二票档',12,2,2)",
                tier, session, stock, stock, tier + 1, session);
    }

    private int count(long session) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ticket_order WHERE session_id=? AND status='CONFIRMED'",
                Integer.class, session);
    }

    private Reply awaitConfirmed(String token, String id) throws Exception {
        eventually(() -> "CONFIRMED".equals(get("/api/orders/" + id, token).json().path("status").asText()));
        return get("/api/orders/" + id, token);
    }

    private void eventually(BooleanSupplier check) throws Exception {
        long start = System.nanoTime();
        while (!check.getAsBoolean()) {
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(25));
            Thread.sleep(250);
        }
    }

    private Reply grab(long show, long tier, String token) {
        return send("POST", "/api/shows/" + show + "/grab", "{\"tierId\":" + tier + "}", token).join();
    }

    private String login(String name) {
        Reply reply = send("POST", "/api/auth/login", "{\"username\":\"" + name + "\"}", null).join();
        assertThat(reply.code()).describedAs(reply.response().body()).isEqualTo(200);
        return reply.json().get("token").asText();
    }

    private Reply get(String path, String token) { return send("GET", path, null, token).join(); }

    private CompletableFuture<Reply> send(String method, String path, String body, String token) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        long start = System.nanoTime();
        return http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString())
                .thenApply(response -> new Reply(response, (System.nanoTime() - start) / 1_000_000));
    }

    private record Reply(HttpResponse<String> response, long ms) {
        int code() { return response.statusCode(); }
        JsonNode json() {
            try {
                return new ObjectMapper().readTree(response.body());
            } catch (Exception error) {
                throw new AssertionError(response.body(), error);
            }
        }
    }
}

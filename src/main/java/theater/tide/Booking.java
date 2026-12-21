package theater.tide;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.MDC;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import theater.tide.Models.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

@Service
class Booking {
    static final String BACKLOG = "tide:{booking}:dispatch";
    private static final String ORDER_QUERY = """
            SELECT o.id,o.session_id,s.title,o.tier_id,t.name,o.status,t.price,o.created_at
            FROM ticket_order o JOIN show_session s ON o.session_id=s.id
            JOIN ticket_tier t ON o.tier_id=t.id WHERE o.buyer=?
            """;
    private final ShowCatalog catalog;
    private final SessionCache cache;
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final MeterRegistry metrics;

    Booking(ShowCatalog catalog, SessionCache cache, JdbcTemplate jdbc, StringRedisTemplate redis,
            ObjectMapper json, MeterRegistry metrics) {
        this.catalog = catalog;
        this.cache = cache;
        this.jdbc = jdbc;
        this.redis = redis;
        this.json = json;
        this.metrics = metrics;
    }

    record Event(Reservation reservation, String traceId) {}

    Grab grab(long sessionId, long tierId, String buyer) {
        Detail detail = catalog.detail(sessionId);
        if (detail.tiers().stream().noneMatch(tier -> tier.id() == tierId)) {
            throw new ApiError(400, "INVALID_TIER", "所选票档不属于该场次。");
        }
        String id = UUID.randomUUID().toString();
        String payload;
        try {
            payload = json.writeValueAsString(new Event(new Reservation(id, buyer, sessionId, tierId), MDC.get("traceId")));
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Cannot serialize booking reservation", error);
        }
        String result = redis.execute(Scripts.RESERVE, List.of(ShowCatalog.stockKey(tierId),
                        buyersKey(sessionId), ordersKey(buyer), BACKLOG),
                buyer, id, Long.toString(sessionId), payload,
                Long.toString(detail.session().saleStartsAt().toEpochMilli()),
                Long.toString(detail.session().saleEndsAt().toEpochMilli()));
        String[] parts = result.split(":", 2);
        metrics.counter("tide.booking.requests", "result", parts[0]).increment();
        return new Grab(parts[0], parts.length == 2 ? parts[1] : null);
    }

    List<Order> orders(String buyer) {
        List<Order> result = new ArrayList<>(jdbc.query(ORDER_QUERY, this::mapOrder, buyer));
        var seen = new HashSet<>(result.stream().map(Order::id).toList());
        redis.<String, String>opsForHash().entries(ordersKey(buyer)).forEach((id, session) -> {
            if (!seen.contains(id)) result.add(pending(id, session));
        });
        result.sort(Comparator.comparing(Order::createdAt, Comparator.nullsFirst(Comparator.reverseOrder())));
        return result;
    }

    Order order(String buyer, String id) {
        var found = jdbc.query(ORDER_QUERY + " AND o.id=?", this::mapOrder, buyer, id);
        if (!found.isEmpty()) return found.getFirst();
        String session = redis.<String, String>opsForHash().get(ordersKey(buyer), id);
        if (session == null) throw new ApiError(404, "ORDER_NOT_FOUND", "未找到这个订单。");
        return pending(id, session);
    }

    private Order mapOrder(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Order(rs.getString("id"), rs.getLong("session_id"), rs.getString("title"),
                rs.getLong("tier_id"), rs.getString("name"), rs.getBigDecimal("price"),
                rs.getString("status"), rs.getTimestamp("created_at").toInstant());
    }

    private Order pending(String id, String sessionId) {
        long session = Long.parseLong(sessionId);
        Session record = cache.read(session).session();
        return new Order(id, session, record == null ? "演出场次" : record.title(), null, null, null, "PENDING", null);
    }

    static String buyersKey(long session) { return "tide:{booking}:buyers:" + session; }
    private static String ordersKey(String buyer) { return "tide:{booking}:orders:" + buyer; }
}

package theater.tide;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import theater.tide.Models.*;
import theater.tide.persistence.SessionMapper;
import java.time.Instant;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;

@Service
class ShowCatalog {
    private final SessionMapper sessions;
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;
    private final SessionCache cache;

    ShowCatalog(SessionMapper sessions, JdbcTemplate jdbc, StringRedisTemplate redis, SessionCache cache) {
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.redis = redis;
        this.cache = cache;
    }

    List<Detail> list(String category, String q) {
        QueryWrapper<Session> query = new QueryWrapper<Session>().orderByAsc("starts_at", "id");
        if (!category.isBlank()) query.eq("category", category.strip());
        // Literal substring matching also treats user-entered % and _ as text.
        if (!q.isBlank()) query.apply("LOCATE({0}, CONCAT_WS(' ', title, venue, summary)) > 0", q.strip());
        query.last("LIMIT 100");
        return sessions.selectList(query).stream().map(session -> detail(session.id())).toList();
    }

    Detail detail(long id) {
        SessionCache.Snapshot value = cache.read(id);
        if (value.session() == null) throw new ApiError(404, "NOT_FOUND", "未找到这个场次。");
        List<Tier> tiers = value.tiers().stream().map(tier ->
                new Tier(tier.id(), tier.name(), tier.price(), tier.capacity(), available(tier.id(), tier.stock()))
        ).toList();
        return new Detail(value.session(), tiers, Instant.now());
    }

    int available(long tierId, int databaseStock) {
        String key = stockKey(tierId);
        String value = redis.opsForValue().get(key);
        if (value == null) {
            redis.opsForValue().setIfAbsent(key, Integer.toString(databaseStock));
            value = redis.opsForValue().get(key);
        }
        if (value == null) throw new ApiError(503, "STOCK_UNAVAILABLE", "余票暂不可用。");
        return Integer.parseInt(value);
    }

    static String stockKey(long tier) {
        return "tide:{booking}:stock:" + tier;
    }

    List<OrganizerRow> stats() {
        return jdbc.query("""
                SELECT s.id, s.title, t.name, t.id AS tier_id, t.capacity, t.stock,
                  (SELECT COUNT(*) FROM ticket_order o WHERE o.tier_id=t.id AND o.status='CONFIRMED') AS confirmed
                FROM ticket_tier t JOIN show_session s ON s.id=t.session_id ORDER BY s.id,t.id
                """, (rs, row) -> new OrganizerRow(rs.getLong("id"), rs.getString("title"),
                rs.getString("name"), rs.getInt("capacity"), rs.getInt("stock"),
                available(rs.getLong("tier_id"), rs.getInt("stock")), rs.getLong("confirmed")));
    }
}

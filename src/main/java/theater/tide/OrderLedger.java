package theater.tide;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import theater.tide.Models.Reservation;

@Service
class OrderLedger {
    enum Result { CONFIRMED, FAILED, ALREADY_CONFIRMED, ALREADY_FAILED }

    private final JdbcTemplate jdbc;

    OrderLedger(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Result settle(Reservation order, boolean deadLetter) {
        jdbc.update("""
                INSERT INTO ticket_order(id,buyer,session_id,tier_id,status) VALUES(?,?,?,?,'PENDING')
                ON DUPLICATE KEY UPDATE id=id
                """, order.id(), order.buyer(), order.sessionId(), order.tierId());
        String status = jdbc.queryForObject("SELECT status FROM ticket_order WHERE id=? FOR UPDATE",
                String.class, order.id());
        if ("CONFIRMED".equals(status)) return Result.ALREADY_CONFIRMED;
        if ("FAILED".equals(status)) return Result.ALREADY_FAILED;
        if (!deadLetter && confirm(order)) {
            jdbc.update("INSERT INTO cache_outbox(id,session_id) VALUES(?,?)", order.id(), order.sessionId());
            return Result.CONFIRMED;
        }
        jdbc.update("UPDATE ticket_order SET status='FAILED' WHERE id=?", order.id());
        return Result.FAILED;
    }

    private boolean confirm(Reservation order) {
        // Claim the MySQL unique slot for this buyer before decrementing SQL stock.
        try {
            jdbc.update("UPDATE ticket_order SET status='CONFIRMED' WHERE id=?", order.id());
        } catch (DuplicateKeyException duplicate) {
            return false;
        }
        return jdbc.update("""
                UPDATE ticket_tier SET stock=stock-1 WHERE id=? AND session_id=? AND stock>0
                """, order.tierId(), order.sessionId()) == 1;
    }
}

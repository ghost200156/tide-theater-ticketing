package theater.tide;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import theater.tide.Models.Reservation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OrderLedgerTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final OrderLedger ledger = new OrderLedger(jdbc);
    private final Reservation order = new Reservation("ticket", "buyer", 71, 711);

    @Test
    void confirmedReplayDoesNotDecrementStock() {
        when(jdbc.queryForObject(anyString(), eq(String.class), eq("ticket"))).thenReturn("CONFIRMED");
        assertThat(ledger.settle(order, true)).isEqualTo(OrderLedger.Result.ALREADY_CONFIRMED);
        verify(jdbc, never()).update(contains("stock=stock-1"), any(), any());
    }

    @Test
    void guardsStockAndWritesOutboxAfterDecrement() {
        when(jdbc.queryForObject(anyString(), eq(String.class), eq("ticket"))).thenReturn("PENDING");
        when(jdbc.update(contains("stock=stock-1"), eq(711L), eq(71L))).thenReturn(1);
        assertThat(ledger.settle(order, false)).isEqualTo(OrderLedger.Result.CONFIRMED);
        InOrder sequence = inOrder(jdbc);
        sequence.verify(jdbc).update(contains("status='CONFIRMED'"), eq("ticket"));
        sequence.verify(jdbc).update(contains("stock=stock-1"), eq(711L), eq(71L));
        sequence.verify(jdbc).update(contains("INSERT INTO cache_outbox"), eq("ticket"), eq(71L));
    }

    @Test
    void duplicateBuyerDoesNotTouchStock() {
        when(jdbc.queryForObject(anyString(), eq(String.class), eq("ticket"))).thenReturn("PENDING");
        when(jdbc.update(contains("status='CONFIRMED'"), eq("ticket"))).thenThrow(new DuplicateKeyException("buyer"));
        assertThat(ledger.settle(order, false)).isEqualTo(OrderLedger.Result.FAILED);
        verify(jdbc, never()).update(contains("stock=stock-1"), any(), any());
    }

    @Test
    void databaseStockGuardLeavesFailedOrderWithoutOutbox() {
        when(jdbc.queryForObject(anyString(), eq(String.class), eq("ticket"))).thenReturn("PENDING");
        assertThat(ledger.settle(order, false)).isEqualTo(OrderLedger.Result.FAILED);
        verify(jdbc).update(contains("status='FAILED'"), eq("ticket"));
        verify(jdbc, never()).update(contains("INSERT INTO cache_outbox"), any(), any());
    }
}

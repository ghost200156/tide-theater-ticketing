package theater.tide;

import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class Models {
    private Models() {}

    @TableName("show_session")
    public record Session(long id, String title, String category, String venue, String summary,
                          String artwork, Instant startsAt, Instant saleStartsAt, Instant saleEndsAt) {}

    public record Tier(long id, String name, BigDecimal price, int capacity, int stock) {}

    public record Detail(Session session, List<Tier> tiers, Instant serverTime) {}

    public record Reservation(String id, String buyer, long sessionId, long tierId) {}

    public record Order(String id, long sessionId, String title, Long tierId, String tier,
                        BigDecimal price, String status, Instant createdAt) {}

    public record Grab(String status, String orderId) {}

    public record OrganizerRow(long sessionId, String title, String tier, int capacity,
                               int databaseStock, int available, long confirmed) {}

    public record Outbox(String id, long sessionId) {}
}

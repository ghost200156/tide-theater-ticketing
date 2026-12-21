package theater.tide;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import theater.tide.Models.*;
import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api")
class TideApi {
    private final ShowCatalog catalog;
    private final Booking booking;
    private final RequestIdentity identity;
    private final Messaging messaging;

    TideApi(ShowCatalog catalog, Booking booking, RequestIdentity identity, Messaging messaging) {
        this.catalog = catalog;
        this.booking = booking;
        this.identity = identity;
        this.messaging = messaging;
    }

    @PostMapping("/auth/login")
    @RateLimit(key = "login", global = 1500, ip = 450)
    public RequestIdentity.Token login(@RequestBody RequestIdentity.Login input) {
        return identity.login(input);
    }

    @GetMapping("/shows")
    @RateLimit(key = "show-list", global = 1200, ip = 180)
    public List<Detail> shows(@RequestParam(defaultValue = "") String category,
                              @RequestParam(defaultValue = "") String q) {
        return catalog.list(category, q);
    }

    @GetMapping("/shows/{id}")
    @RateLimit(key = "show-detail", global = 2500, ip = 400)
    public Detail show(@PathVariable long id) {
        return catalog.detail(id);
    }

    record Selection(long tierId) {}

    @PostMapping("/shows/{id}/grab")
    @RateLimit(key = "grab", global = 1500, ip = 350, user = 5)
    public ResponseEntity<Grab> grab(@PathVariable long id, @RequestBody Selection selection,
                                    HttpServletRequest request) {
        Grab result = booking.grab(id, selection.tierId(), identity.require(request).username());
        int status = switch (result.status()) {
            case "ACCEPTED" -> 202;
            case "EXISTING" -> 200;
            default -> 409;
        };
        return ResponseEntity.status(status).body(result);
    }

    @GetMapping("/orders")
    @RateLimit(key = "orders", global = 3000, ip = 1000, user = 30)
    public List<Order> orders(HttpServletRequest request) {
        return booking.orders(identity.require(request).username());
    }

    @GetMapping("/orders/{id}")
    @RateLimit(key = "order-result", global = 3000, ip = 1100, user = 60)
    public Order order(@PathVariable String id, HttpServletRequest request) {
        return booking.order(identity.require(request).username(), id);
    }

    record OrganizerStats(List<OrganizerRow> tiers, long dispatchBacklog, Instant serverTime) {}

    @GetMapping("/organizer/stats")
    @RateLimit(key = "stats", global = 200, ip = 80, user = 40)
    public OrganizerStats stats(HttpServletRequest request) {
        if (!identity.require(request).organizer()) {
            throw new ApiError(403, "ORGANIZER_REQUIRED", "请使用主办方口令登录。");
        }
        return new OrganizerStats(catalog.stats(), messaging.backlog(), Instant.now());
    }
}

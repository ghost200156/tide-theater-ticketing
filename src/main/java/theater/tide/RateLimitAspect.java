package theater.tide;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Aspect
@Component
class RateLimitAspect {
    private final StringRedisTemplate redis;
    private final HttpServletRequest request;
    private final RequestIdentity identity;
    private final MeterRegistry metrics;

    RateLimitAspect(StringRedisTemplate redis, HttpServletRequest request, RequestIdentity identity,
                    MeterRegistry metrics) {
        this.redis = redis;
        this.request = request;
        this.identity = identity;
        this.metrics = metrics;
    }

    @Before("@annotation(limit)")
    public void verify(RateLimit limit) {
        String prefix = "tide:rate:{" + limit.key() + "}:";
        List<String> keys = new ArrayList<>();
        List<String> args = new ArrayList<>(List.of(
                Long.toString(limit.seconds() * 1000L), UUID.randomUUID().toString()));
        add(keys, args, prefix + "global", limit.global());
        add(keys, args, prefix + "ip:" + request.getRemoteAddr(), limit.ip());
        if (limit.user() > 0) {
            add(keys, args, prefix + "user:" + identity.require(request).username(), limit.user());
        }
        Long retry = redis.execute(Scripts.RATE, keys, args.toArray());
        if (retry != null && retry > 0) {
            metrics.counter("tide.rate.rejected", "action", limit.key()).increment();
            throw new ApiError(429, "RATE_LIMITED", "操作太快，请稍等后重试。", (retry + 999) / 1000);
        }
    }

    private void add(List<String> keys, List<String> args, String key, int limit) {
        if (limit > 0) {
            keys.add(key);
            args.add(Integer.toString(limit));
        }
    }
}

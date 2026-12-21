package theater.tide;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;

@Component
class TraceFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String traceId = UUID.randomUUID().toString();
        response.setHeader("X-Trace-Id", traceId);
        if (request.getRequestURI().startsWith("/api/")) response.setHeader("Cache-Control", "no-store");
        try (var trace = MDC.putCloseable("traceId", traceId)) {
            chain.doFilter(request, response);
        }
    }
}

@Component
class RequestIdentity {
    private static final String PRINCIPAL = RequestIdentity.class.getName();
    private final StringRedisTemplate redis;
    private final String organizerCode;

    RequestIdentity(StringRedisTemplate redis, @Value("${tide.organizer-code}") String organizerCode) {
        this.redis = redis;
        this.organizerCode = organizerCode;
    }

    record Principal(String username, boolean organizer) {}
    record Login(String username, String organizerCode) {}
    record Token(String token, String username, boolean organizer) {}

    Token login(Login login) {
        if (login.username() == null || !login.username().matches("[A-Za-z0-9_-]{2,48}")) {
            throw new ApiError(400, "INVALID_USERNAME", "昵称须为 2–48 个字母、数字、下划线或连字符。");
        }
        boolean organizer = login.organizerCode() != null && !login.organizerCode().isBlank();
        if (organizer && !organizerCode.equals(login.organizerCode())) {
            throw new ApiError(403, "INVALID_ORGANIZER_CODE", "主办方口令有误。");
        }
        String username = login.username().toLowerCase(Locale.ROOT);
        String token = UUID.randomUUID().toString();
        redis.opsForValue().set("tide:auth:" + token, (organizer ? "1:" : "0:") + username, Duration.ofHours(12));
        return new Token(token, username, organizer);
    }

    Principal require(HttpServletRequest request) {
        if (request.getAttribute(PRINCIPAL) instanceof Principal principal) return principal;
        String header = request.getHeader("Authorization");
        if (header != null && header.matches("Bearer [a-f0-9-]{36}")) {
            String value = redis.opsForValue().get("tide:auth:" + header.substring(7));
            if (value != null) {
                Principal principal = new Principal(value.substring(2), value.startsWith("1:"));
                request.setAttribute(PRINCIPAL, principal);
                return principal;
            }
        }
        throw new ApiError(401, "LOGIN_REQUIRED", "请先登录，演出票将绑定到你的昵称。");
    }
}

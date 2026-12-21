package theater.tide;

import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import java.util.Map;

final class ApiError extends RuntimeException {
    final int status;
    final String code;
    final long retryAfter;

    ApiError(int status, String code, String message) {
        this(status, code, message, 0);
    }

    ApiError(int status, String code, String message, long retryAfter) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfter = retryAfter;
    }
}

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(ApiError.class)
    ResponseEntity<Map<String, String>> known(ApiError error, HttpServletResponse response) {
        if (error.retryAfter > 0) {
            response.setHeader("Retry-After", Long.toString(error.retryAfter));
        }
        return ResponseEntity.status(error.status).body(Map.of(
                "code", error.code, "message", error.getMessage(), "traceId", MDC.get("traceId")));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> malformed(HttpServletResponse response) {
        return known(new ApiError(400, "BAD_REQUEST", "请求内容格式有误。"), response);
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Map<String, String>> unavailable(DataAccessException error, HttpServletResponse response) {
        org.slf4j.LoggerFactory.getLogger(ApiErrors.class).warn("Data store unavailable", error);
        return known(new ApiError(503, "SERVICE_BUSY", "查询暂时繁忙，请稍后重试。", 2), response);
    }
}

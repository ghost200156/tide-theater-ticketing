package theater.tide;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.RedisScript;

final class Scripts {
    private Scripts() {}

    static final RedisScript<String> RESERVE = load("reserve", String.class);
    static final RedisScript<Long> RELEASE = load("release", Long.class);
    static final RedisScript<Long> RATE = load("rate", Long.class);
    static final RedisScript<Long> UNLOCK = load("unlock", Long.class);
    static final RedisScript<Long> CACHE_WRITE = load("cache-write", Long.class);

    private static <T> RedisScript<T> load(String name, Class<T> type) {
        return RedisScript.of(new ClassPathResource("lua/" + name + ".lua"), type);
    }
}

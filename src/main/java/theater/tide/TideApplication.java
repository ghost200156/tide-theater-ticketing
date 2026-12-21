package theater.tide;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@MapperScan("theater.tide.persistence")
public class TideApplication {
    public static void main(String[] args) {
        SpringApplication.run(TideApplication.class, args);
    }
}

package io.github.liqihua.groundedrun;

import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@EnableScheduling
@SpringBootApplication
public class GroundedRunApplication {
    public static void main(String[] args) {
        SpringApplication.run(GroundedRunApplication.class, args);
    }
}

package com.aionn.ucp;

import com.aionn.platform.infrastructure.config.JacksonConfig;
import com.aionn.platform.infrastructure.scheduling.DistributedSchedulerLockConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.time.Clock;

@SpringBootApplication(scanBasePackages = {
        "com.aionn.ucp",
        "com.aionn.platform.infrastructure.web.idempotency"
})
@Import({ DistributedSchedulerLockConfiguration.class, JacksonConfig.class })
public class UcpApplication {

    public static void main(String[] args) {
        SpringApplication.run(UcpApplication.class, args);
    }

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}

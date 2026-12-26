package com.inksight;

import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableAsync
@EnableScheduling
public class InksightApplication {
    public static void main(String[] args) {
        // 날짜·시각은 서버가 어디에 있든 한국 시간으로 남긴다(MySQL 접속의 serverTimezone과 같게)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
        SpringApplication.run(InksightApplication.class, args);
    }

    /** 메일은 몇 분씩 걸리는 사진 읽기 뒤에서 기다리지 않게 따로 보낸다. defaultCandidate=false라야 기본 실행기도 그대로 만들어진다 */
    @Bean(defaultCandidate = false)
    ThreadPoolTaskExecutor mailExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setThreadNamePrefix("mail-");
        return executor;
    }
}

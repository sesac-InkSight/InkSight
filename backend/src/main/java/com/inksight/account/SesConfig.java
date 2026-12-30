package com.inksight.account;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sesv2.SesV2Client;

/**
 * 메일을 보내는 Amazon SES 연결. INKSIGHT_SES_REGION이 있을 때만 만든다.
 * 키는 설정으로 받지 않는다. 서버에서는 EC2 역할의 권한을 AWS SDK가 알아서 쓴다.
 */
@Configuration
@ConditionalOnExpression("!'${inksight.ses-region:}'.isBlank()")
class SesConfig {

    @Bean
    SesV2Client sesClient(@Value("${inksight.ses-region}") String region,
                          @Value("${inksight.mail-from:}") String mailFrom) {
        if (mailFrom.isBlank()) {
            throw new IllegalStateException("INKSIGHT_SES_REGION을 쓰려면 보내는 주소 MAIL_FROM도 넣어야 합니다.");
        }
        return SesV2Client.builder()
                .region(Region.of(region.trim()))
                .httpClientBuilder(UrlConnectionHttpClient.builder()
                        .connectionTimeout(Duration.ofSeconds(5)).socketTimeout(Duration.ofSeconds(10)))
                // SES가 멈춰도 메일 스레드가 묶이지 않게, 다시 시도하는 시간까지 합쳐 끊는다
                .overrideConfiguration(o -> o.apiCallTimeout(Duration.ofSeconds(20)))
                .build();
    }
}

package com.inksight.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sesv2.SesV2Client;

/** SES는 리전을 넣었을 때만 켜진다. 여기서는 AWS에 연결하지 않는다 */
class SesConfigTest {
    private final ApplicationContextRunner app = new ApplicationContextRunner().withUserConfiguration(SesConfig.class);

    @Test
    void offWithoutRegion() {
        app.run(c -> assertThat(c).hasNotFailed().doesNotHaveBean(SesV2Client.class));
        app.withPropertyValues("inksight.ses-region=", "inksight.mail-from=no-reply@example.com")
                .run(c -> assertThat(c).hasNotFailed().doesNotHaveBean(SesV2Client.class));
    }

    @Test
    void onWithRegionAndHasTimeout() {
        app.withPropertyValues("inksight.ses-region=ap-northeast-2", "inksight.mail-from=no-reply@example.com").run(c -> {
            var conf = c.getBean(SesV2Client.class).serviceClientConfiguration();
            assertThat(conf.region()).isEqualTo(Region.AP_NORTHEAST_2);
            assertThat(conf.overrideConfiguration().apiCallTimeout()).contains(Duration.ofSeconds(20));
        });
    }

    @Test
    void regionWithoutSenderStopsStartup() {
        app.withPropertyValues("inksight.ses-region=ap-northeast-2", "inksight.mail-from=")
                .run(c -> assertThat(c).getFailure().rootCause().hasMessageContaining("MAIL_FROM"));
    }
}

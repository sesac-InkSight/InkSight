package com.inksight.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 이미 적용한 SQL 파일을 고치면 기존 DB를 쓰는 서버가 시작되지 않는다. 시험은 늘 빈 DB라 모르므로 파일마다 체크섬을 적어 둔다.
 * 이 시험이 실패하면: 있는 파일은 되돌리고 새 파일을 만든다. 새 파일을 추가했다면 아래에 한 줄을 더한다(주석만 고쳐도 체크섬이 바뀐다).
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:checksum;MODE=MySQL")
class MigrationChecksumTest {
    private static final Map<String, Integer> APPLIED = Map.ofEntries(
            Map.entry("1", 1061823251),
            Map.entry("8", -1677576351),
            Map.entry("9", 612167946),
            Map.entry("10", 1398441027),
            Map.entry("11", -1851314738),
            Map.entry("12", -1455261719),
            Map.entry("13", -1850945177),
            Map.entry("14", 1502049711),
            Map.entry("15", 790292116),
            Map.entry("16", 1699718086),
            Map.entry("17", -414749020),
            Map.entry("18", 237936342),
            Map.entry("21", 115584844),
            Map.entry("22", 1305570740),
            Map.entry("23", 1628462470),
            Map.entry("24", -1567295183),
            Map.entry("25", -1820078751));

    @Autowired Flyway flyway;

    @Test
    void appliedMigrationFilesAreNotEdited() {
        Map<String, Integer> now = Arrays.stream(flyway.info().applied())
                .filter(m -> m.getVersion() != null)
                .collect(Collectors.toMap(m -> m.getVersion().getVersion(), m -> m.getChecksum()));

        assertThat(now).isEqualTo(APPLIED);
    }
}

package com.inksight.exam;

import com.inksight.common.CryptoConverter;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 암호화 도입 전에 만든 EXAM_CODING을 맞춘다. response 칸을 TEXT로 넓히고(암호문이 더 길다),
 * 평문으로 저장된 값을 암호화한다. 여러 번 실행해도 안전하다.
 */
@Component
public class ExamCodingMigration implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(ExamCodingMigration.class);
    private static final List<String> COLUMNS = List.of("response", "reason", "area");

    private final JdbcTemplate jdbc;
    private final CryptoConverter crypto;

    public ExamCodingMigration(JdbcTemplate jdbc, CryptoConverter crypto) {
        this.jdbc = jdbc;
        this.crypto = crypto;
    }

    @Override
    public void run(@NonNull ApplicationArguments args) {
        jdbc.execute("ALTER TABLE exam_coding MODIFY COLUMN response TEXT NOT NULL");
        int rows = 0;
        for (Map<String, Object> r : jdbc.queryForList("SELECT coding_id, response, reason, area FROM exam_coding")) {
            boolean changed = false;
            Object[] args2 = new Object[4];
            for (int i = 0; i < COLUMNS.size(); i++) {
                String v = (String) r.get(COLUMNS.get(i));
                if (v != null && !crypto.isEncrypted(v)) {
                    v = crypto.encrypt(v);
                    changed = true;
                }
                args2[i] = v;
            }
            if (changed) {
                args2[3] = r.get("coding_id");
                jdbc.update("UPDATE exam_coding SET response = ?, reason = ?, area = ? WHERE coding_id = ?", args2);
                rows++;
            }
        }
        if (rows > 0) {
            log.info("평문으로 저장된 EXAM_CODING {}행을 암호화했습니다.", rows);
        }
    }
}

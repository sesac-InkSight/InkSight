package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.common.AppProperties;
import com.inksight.common.CryptoConverter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

class ExamMigrationTest {
    @TempDir Path dir;

    @Test
    void preservesUnassignedExamAndReservesItsIds() {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:examupgrade;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(dataSource).target("5").load().migrate();
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("insert into users (user_id, login_id, password, role, enroll_at) values (1, 'test@example.com', 'hash', 'USER', now())");
        jdbc.update("""
                insert into file (file_id, client_code, client_name, exam_date, state, created_at, file_name, record_version)
                values (22, 'P-22', 'old name', '2026-12-01', 'EXAMINATION', now(), 'old-name-22.json', 12)
                """);
        jdbc.update("insert into exam_coding (coding_id, exam_id, card_no, response_no, response) values (35, 22, 1, 1, 'saved')");
        jdbc.update("insert into ocr_job (ocr_id, exam_id, image_path, status, created_at) values (44, 22, 'stored.jpg', 'CONFIRMED', now())");

        Flyway.configure().dataSource(dataSource).load().migrate();
        assertThat(jdbc.queryForObject("select count(*) from exam", Long.class)).isZero();
        assertThat(jdbc.queryForObject("select state from exam_pending where exam_id=22", String.class)).isEqualTo("EXAMINATION");
        assertThat(jdbc.queryForObject("select record_version from exam_pending where exam_id=22", Long.class)).isEqualTo(12L);
        assertThat(jdbc.queryForObject("select response from exam_pending_coding where exam_id=22 and coding_id=35", String.class)).isEqualTo("saved");
        assertThat(jdbc.queryForObject("select status from exam_pending_ocr where exam_id=22 and ocr_id=44", String.class)).isEqualTo("CONFIRMED");
        jdbc.update("insert into exam (user_id, client_code) values (1, 'NEW')");
        assertThat(jdbc.queryForObject("select exam_id from exam where client_code='NEW'", Long.class)).isGreaterThan(22L);
    }

    @Test
    void movesLegacyDocumentAndKeepsItsRemainingContentOnRetry() throws Exception {
        var props = new AppProperties(dir.toString(), null, null, null, null);
        var crypto = new CryptoConverter("ZGV2LW9ubHktaW5rc2lnaHQta2V5LTMyYnl0ZXMhISE=");
        var storage = new ExamStorage(props, crypto);
        Path previous = storage.pathOf("old-name-22.json");
        Files.writeString(previous, crypto.encrypt("""
                {"id":22,"clientName":"old name","examDate":"2026-12-01","responses":[{"response":"saved"}]}
                """));

        assertThat(storage.migrateLegacy(22L, "old-name-22.json")).isTrue();
        assertThat(storage.migrateLegacy(22L, "old-name-22.json")).isTrue();
        assertThat(previous).doesNotExist();
        String stored = Files.readString(storage.pathOf(ExamStorage.fileNameOf(22L)));
        assertThat(crypto.isEncrypted(stored)).isTrue();
        var json = JsonMapper.builder().build().readTree(crypto.decrypt(stored));
        assertThat(json.has("clientName")).isFalse();
        assertThat(json.has("examDate")).isFalse();
        assertThat(json.path("responses").path(0).path("response").asString()).isEqualTo("saved");
    }
}

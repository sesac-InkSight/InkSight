package com.inksight.audit;

import com.inksight.common.AppProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 누가 어떤 내담자 기록을 열람·수정·삭제했는지 남기는 감사 기록.
 * 하루에 파일 하나(audit-yyyy-MM-dd.jsonl)에 한 줄씩(JSON) 덧붙인다. 내담자 이름·반응 같은 내용은 적지 않고,
 * 누가·언제·어느 검사에·무엇을 했는지만 적는다. 기록에 실패해도 요청은 막지 않고 서버 로그에 오류만 남긴다.
 * shortcut: 파일은 지우거나 고칠 수 있는 일반 파일이다(변조 방지는 없다). 보존 기간·조회 화면이 필요해지면 DB 표로 옮긴다.
 */
@Component
public class AuditLog {
    private static final Logger log = LoggerFactory.getLogger(AuditLog.class);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    /** action: VIEW | CREATE | WRITE | DELETE | DOWNLOAD. examId와 jobId는 알 수 있을 때만 채운다. */
    public record Entry(String time, String actor, String role, String ip, String action, String method, String path,
                        Long examId, Long jobId, int status) {}

    private final Path dir;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public AuditLog(AppProperties props) {
        this.dir = Path.of(props.storagePath(), "audit").toAbsolutePath().normalize();
    }

    public Path dir() {
        return dir;
    }

    public synchronized void record(Entry e) {
        try {
            Files.createDirectories(dir);
            Path file = dir.resolve("audit-" + LocalDate.now() + ".jsonl");
            Files.writeString(file, mapper.writeValueAsString(e) + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException ex) {
            log.error("감사 기록을 남기지 못했습니다: {} {}", e.method(), e.path(), ex);
        }
    }

    static String now() {
        return LocalDateTime.now().format(TIME); // toString()은 초가 0이면 초를 빼므로 형식을 고정한다
    }
}

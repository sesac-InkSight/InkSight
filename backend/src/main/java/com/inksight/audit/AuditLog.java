package com.inksight.audit;

import com.inksight.common.AppProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 누가 어떤 내담자 기록을 열람·수정·삭제했는지 남기는 감사 기록.
 * 하루에 파일 하나(audit-yyyy-MM-dd.jsonl)에 한 줄씩(JSON) 덧붙인다. 내담자 이름·반응 같은 내용은 적지 않고,
 * 누가·언제·어느 검사에·무엇을 했는지만 적는다. 기록에 실패해도 요청은 막지 않고 서버 로그에 오류만 남긴다.
 * 보존 기간(inksight.audit-retention-days, 기본 730일=2년)이 지난 날짜의 파일은 하루에 한 번 지운다. 내담자 검사는
 * 민감한 정보라서 접속기록을 길게 두는 기준(개인정보 안전성 확보조치 기준의 1~2년 이상)에 맞춰 넉넉히 잡았다. 법적 기준은 기관 상황에 맞게 확인한다.
 * shortcut: 파일은 지우거나 고칠 수 있는 일반 파일이고(변조 방지는 없다), 조회는 기간 안의 파일을 처음부터 읽는다. 느려지거나 변조를 막아야 하면 DB 표로 옮긴다.
 */
@Component
public class AuditLog {
    private static final Logger log = LoggerFactory.getLogger(AuditLog.class);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    /** action: VIEW | CREATE | WRITE | DELETE | DOWNLOAD. examId와 jobId는 알 수 있을 때만 채운다. */
    public record Entry(String time, String actor, String role, String ip, String action, String method, String path,
                        Long examId, Long jobId, int status) {}

    private static final Pattern FILE = Pattern.compile("audit-(\\d{4}-\\d{2}-\\d{2})\\.jsonl");

    private final Path dir;
    private final int retentionDays;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public AuditLog(AppProperties props, @Value("${inksight.audit-retention-days:730}") int retentionDays) {
        this.dir = Path.of(props.storagePath(), "audit").toAbsolutePath().normalize();
        this.retentionDays = retentionDays;
    }

    /** 보존 기간이 지난 날짜의 파일을 하루에 한 번 지운다. 0 이하면 지우지 않는다. */
    @Scheduled(initialDelay = 60_000, fixedDelay = 86_400_000)
    void cleanUp() {
        int n = deleteExpired(LocalDate.now());
        if (n > 0) {
            log.info("보존 기간({}일)이 지난 감사 기록 파일 {}개를 지웠습니다.", retentionDays, n);
        }
    }

    /** 파일 이름의 날짜가 오늘 기준 보존 기간보다 오래된 감사 기록 파일을 지운다. 이름이 형식에 맞지 않는 파일은 건드리지 않는다. */
    synchronized int deleteExpired(LocalDate today) {
        if (retentionDays <= 0 || !Files.isDirectory(dir)) {
            return 0;
        }
        LocalDate cutoff = today.minusDays(retentionDays);
        int deleted = 0;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                Matcher m = FILE.matcher(f.getFileName().toString());
                if (m.matches() && LocalDate.parse(m.group(1)).isBefore(cutoff) && Files.deleteIfExists(f)) {
                    deleted++;
                }
            }
        } catch (IOException | RuntimeException e) {
            log.error("오래된 감사 기록을 지우지 못했습니다.", e);
        }
        return deleted;
    }

    public Path dir() {
        return dir;
    }

    /** 조건에 맞는 기록을 최신 것부터 page쪽만 돌려준다. total은 조건에 맞는 전체 수다 */
    public Found find(LocalDate from, LocalDate to, Predicate<Entry> match, int page, int size) {
        List<Entry> items = new ArrayList<>();
        long total = 0;
        long skip = (long) page * size;
        if (!Files.isDirectory(dir)) {
            return new Found(items, total);
        }
        try (Stream<Path> files = Files.list(dir)) {
            // 파일 이름에 날짜가 있어 이름 역순이 최신순이다
            for (Path f : files.sorted(Comparator.reverseOrder()).toList()) {
                Matcher m = FILE.matcher(f.getFileName().toString());
                if (!m.matches()) {
                    continue;
                }
                LocalDate day = LocalDate.parse(m.group(1));
                if (day.isBefore(from) || day.isAfter(to)) {
                    continue;
                }
                List<String> lines;
                try {
                    lines = Files.readAllLines(f, StandardCharsets.UTF_8);
                } catch (NoSuchFileException gone) {
                    continue; // 읽는 사이에 보존 기간이 지나 지워졌다
                }
                for (int i = lines.size() - 1; i >= 0; i--) {
                    Entry e;
                    try {
                        e = mapper.readValue(lines.get(i), Entry.class);
                    } catch (RuntimeException broken) {
                        continue; // 쓰는 중이거나 깨진 줄
                    }
                    if (match.test(e) && total++ >= skip && items.size() < size) {
                        items.add(e);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("감사 기록을 읽지 못했습니다.", e);
        }
        return new Found(items, total);
    }

    public record Found(List<Entry> items, long total) {}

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

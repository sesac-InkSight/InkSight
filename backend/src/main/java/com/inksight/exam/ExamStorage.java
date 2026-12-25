package com.inksight.exam;

import com.inksight.common.ApiException;
import com.inksight.common.AppProperties;
import com.inksight.common.CryptoConverter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 검사 기록을 로컬 JSON 파일로 읽고 쓴다.
 * 파일명은 정책정의서에 따라 "내담자명-내담자코드-파일ID.json"(이름이 없으면 "내담자코드-파일ID.json").
 */
@Component
public class ExamStorage {
    private static final Logger log = LoggerFactory.getLogger(ExamStorage.class);
    private static final Pattern EXAM_ID = Pattern.compile("-(\\d+)\\.json$");

    /** 같은 검사의 파일은 한 번에 하나만 읽고 쓴다(임시 파일 이름이 같아 겹치면 깨진다). 서버가 하나일 때만 맞다 */
    private final Object[] locks = Stream.generate(Object::new).limit(64).toArray();
    /** 서버가 켜진 뒤 지운 검사 번호 */
    private final Set<String> deleted = ConcurrentHashMap.newKeySet();
    /** 서버가 켜진 뒤 이름이 바뀐 검사의 지금 파일명 */
    private final Map<String, String> renamed = new ConcurrentHashMap<>();
    private final Path dir;
    private final ObjectMapper mapper;
    private final CryptoConverter crypto;

    public ExamStorage(AppProperties props, CryptoConverter crypto) {
        this.crypto = crypto;
        this.dir = Path.of(props.storagePath(), "exams").toAbsolutePath().normalize();
        this.mapper = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException("데이터 폴더를 만들지 못했습니다: " + dir, e);
        }
    }

    public static String fileNameOf(String clientName, String clientCode, long id) {
        String base = (clientName == null || clientName.isBlank() ? "" : clean(clientName) + "-")
                + clean(clientCode) + "-" + id;
        return base + ".json";
    }

    private static String clean(String s) {
        return s.trim().replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
    }

    public Path pathOf(String fileName) {
        return dir.resolve(fileName);
    }

    public boolean exists(String fileName) {
        return fileName != null && Files.exists(pathOf(fileName));
    }

    public ExamDocument read(String fileName) {
        // 암호화한 파일을 풀어 읽는다(암호화 도입 전의 평문 파일도 그대로 읽힌다)
        return mapper.readValue(crypto.decrypt(raw(fileName)), ExamDocument.class);
    }

    public void write(String fileName, ExamDocument doc) {
        doc.setUpdatedAt(LocalDateTime.now().withNano(0).toString());
        put(fileName, crypto.encrypt(mapper.writeValueAsString(doc)));
    }

    /** 파일에 쓸 암호문. 쓰지는 않는다 */
    String seal(ExamDocument doc) {
        return crypto.encrypt(mapper.writeValueAsString(doc));
    }

    /** 디스크에 있는 그대로(암호문) */
    String raw(String fileName) {
        synchronized (lockOf(fileName)) {
            try {
                return Files.readString(pathOf(fileName), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /** 파일이 아직 written 그대로일 때만 original로 바꾼다. 그사이 다른 저장이 쓴 내용은 건드리지 않는다 */
    void restore(String fileName, String written, String original) {
        synchronized (lockOf(fileName)) {
            if (exists(fileName) && raw(fileName).equals(written)) {
                put(fileName, original);
            }
        }
    }

    /** 파일의 예전 보고서를 DB로 옮겼다고 표시한다(#97). 보고서는 남기고, 다른 필드와 수정 시각도 그대로 둔다 */
    void markReportInDb(String fileName, String hash) {
        edit(fileName, json -> json.put("reportInDb", hash));
    }

    /** DB로 옮긴 것을 확인한 예전 보고서를 파일에서 지운다(#97). 다른 필드와 수정 시각은 그대로 둔다 */
    void dropMigratedReport(String fileName) {
        edit(fileName, json -> {
            json.putNull("report");
            json.remove("reportInDb");
        });
    }

    private void edit(String fileName, Consumer<ObjectNode> change) {
        synchronized (lockOf(fileName)) {
            ObjectNode json = (ObjectNode) mapper.readTree(crypto.decrypt(raw(fileName)));
            change.accept(json);
            put(fileName, crypto.encrypt(mapper.writeValueAsString(json)));
        }
    }

    /** 임시 파일에 다 쓴 뒤 바꿔치기한다. 중간에 꺼져도 예전 파일이나 새 파일 중 하나는 온전하다 */
    private void put(String fileName, String text) {
        synchronized (lockOf(fileName)) {
            if (deleted.contains(keyOf(fileName))) {
                // 탈퇴·삭제로 지운 파일을 뒤늦은 저장이 다시 만들면 내담자 기록이 주인 없이 남는다
                throw ApiException.notFound("검사를 찾을 수 없습니다.");
            }
            Path target = pathOf(fileName);
            Path tmp = pathOf(fileName + ".tmp");
            try {
                try (FileChannel out = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING)) {
                    ByteBuffer bytes = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
                    while (bytes.hasRemaining()) {
                        out.write(bytes);
                    }
                    out.force(true);
                }
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /** 파일명 끝의 검사 번호. 이름을 바꿔도 같은 검사면 같다 */
    private static String keyOf(String fileName) {
        Matcher m = EXAM_ID.matcher(fileName);
        return m.find() ? m.group(1) : fileName;
    }

    private Object lockOf(String fileName) {
        return locks[Math.floorMod(keyOf(fileName).hashCode(), locks.length)];
    }

    /** 시작할 때 암호화 도입 전에 저장된 평문 검사 파일을 모두 암호화한다. 이미 암호화된 파일은 건드리지 않는다. 바꾼 수를 돌려준다. */
    @jakarta.annotation.PostConstruct
    public int encryptPlainFiles() {
        int n = 0;
        int failed = 0;
        try (var files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files.filter(x -> x.getFileName().toString().endsWith(".json"))::iterator) {
                try {
                    String text = Files.readString(f, StandardCharsets.UTF_8);
                    if (!crypto.isEncrypted(text)) {
                        put(f.getFileName().toString(), crypto.encrypt(text));
                        n++;
                    }
                } catch (IOException | RuntimeException e) {
                    failed++; // 손상된 파일 하나 때문에 서버가 안 켜지면 안 된다. 파일은 그대로 둔다
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("검사 파일을 암호화하지 못했습니다.", e);
        }
        if (failed > 0) {
            log.error("검사 파일 {}개를 읽거나 암호화하지 못해 그대로 두었습니다.", failed); // 파일명에는 내담자 이름이 있어 남기지 않는다
        }
        return n;
    }

    /** 검사가 없어질 때(삭제·탈퇴) 파일을 지운다. 이 뒤로 같은 검사의 파일은 다시 쓰지 못한다 */
    public void deleteAfterCommit(long id, String fileName) {
        // 파일은 DB 삭제가 커밋된 뒤에 지운다. 커밋이 실패(롤백)했는데 원본 파일만 없어지는 일을 막기 위해서다.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    delete(fileName);
                } catch (RuntimeException e) {
                    // 검사는 이미 지워졌다. 남은 파일은 암호화되어 있고 목록에 나오지 않는다
                    log.warn("검사 {}의 기록 파일을 지우지 못했습니다", id);
                }
            }
        });
    }

    public void delete(String fileName) {
        synchronized (lockOf(fileName)) {
            deleted.add(keyOf(fileName));
            discard(fileName);
            String current = renamed.get(keyOf(fileName));
            if (current != null) {
                discard(current); // 지울 이름을 읽은 뒤에 이름이 바뀌었다
            }
        }
    }

    /** 이름 변경이 커밋된 뒤 옛 파일을 지운다. 그사이 검사가 지워졌으면 새 파일도 지운다 */
    void moved(String oldFile, String newFile) {
        synchronized (lockOf(newFile)) {
            renamed.put(keyOf(newFile), newFile);
            discard(oldFile);
            if (deleted.contains(keyOf(newFile))) {
                discard(newFile);
            }
        }
    }

    /** 파일과 쓰다 만 임시 파일을 지운다 */
    void discard(String fileName) {
        synchronized (lockOf(fileName)) {
            try {
                Files.deleteIfExists(pathOf(fileName));
                Files.deleteIfExists(pathOf(fileName + ".tmp"));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}

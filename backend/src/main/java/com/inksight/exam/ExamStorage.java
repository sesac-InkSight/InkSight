package com.inksight.exam;

import com.inksight.common.AppProperties;
import com.inksight.common.CryptoConverter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 검사 기록을 로컬 JSON 파일로 읽고 쓴다.
 * 로컬 저장 키는 검사 ID로 만든다. 화면의 다운로드 파일명과 별개다.
 */
@Component
public class ExamStorage {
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

    public static String fileNameOf(long id) {
        return "exam-" + id + ".json";
    }

    public Path pathOf(String fileName) {
        Path path = dir.resolve(fileName).normalize();
        if (!dir.equals(path.getParent()) || !path.getFileName().toString().equals(fileName)) {
            throw new IllegalArgumentException("검사 저장 키가 올바르지 않습니다.");
        }
        return path;
    }

    public boolean exists(String fileName) {
        return fileName != null && Files.exists(pathOf(fileName));
    }

    public ExamDocument read(String fileName) {
        try {
            // 암호화한 파일을 풀어 읽는다(암호화 도입 전의 평문 파일도 그대로 읽힌다)
            return mapper.readValue(crypto.decrypt(Files.readString(pathOf(fileName), StandardCharsets.UTF_8)), ExamDocument.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void write(String fileName, ExamDocument doc) {
        doc.setUpdatedAt(LocalDateTime.now().withNano(0).toString());
        writeJson(pathOf(fileName), mapper.writeValueAsString(doc));
    }

    /** 원래 문서의 나머지 필드는 그대로 복사한다. 보류 레코드가 있는 동안 재시도할 수 있다. */
    boolean migrateLegacy(long examId, String oldName) {
        Path target = pathOf(fileNameOf(examId));
        Path source = oldName == null ? target : pathOf(oldName);
        if (!Files.isRegularFile(source)) {
            source = target;
        }
        if (!Files.isRegularFile(source)) {
            return false;
        }
        try {
            String original = Files.readString(source, StandardCharsets.UTF_8);
            if (!(mapper.readTree(crypto.decrypt(original)) instanceof ObjectNode legacy)
                    || legacy.path("id").asLong(-1) != examId) {
                throw new IllegalStateException("보류 검사 문서의 ID가 일치하지 않습니다.");
            }
            ObjectNode document = legacy.deepCopy();
            document.remove(List.of("clientName", "client_name", "examDate", "exam_date"));
            if (!target.equals(source) && Files.exists(target)
                    && !document.equals(mapper.readTree(crypto.decrypt(Files.readString(target, StandardCharsets.UTF_8))))) {
                throw new IllegalStateException("같은 검사 ID의 다른 문서가 이미 있습니다.");
            }
            if (!target.equals(source) || !document.equals(legacy) || !crypto.isEncrypted(original)) {
                writeJson(target, mapper.writeValueAsString(document));
            }
            if (!target.equals(source)) {
                Files.delete(source);
            }
            return true;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void writeJson(Path target, String json) {
        String fileName = target.getFileName().toString();
        Path tmp = target.resolveSibling(fileName + ".tmp");
        try {
            Files.writeString(tmp, crypto.encrypt(json), StandardCharsets.UTF_8);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 시작할 때 암호화 도입 전에 저장된 평문 검사 파일을 모두 암호화한다. 이미 암호화된 파일은 건드리지 않는다. 바꾼 수를 돌려준다. */
    @jakarta.annotation.PostConstruct
    public int encryptPlainFiles() {
        int n = 0;
        try (var files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files.filter(x -> x.getFileName().toString().endsWith(".json"))::iterator) {
                String text = Files.readString(f, StandardCharsets.UTF_8);
                if (!crypto.isEncrypted(text)) {
                    writeJson(f, text);
                    n++;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("검사 파일을 암호화하지 못했습니다.", e);
        }
        return n;
    }

    public void delete(String fileName) {
        try {
            Files.deleteIfExists(pathOf(fileName));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

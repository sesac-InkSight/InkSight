package com.inksight.exam;

import com.inksight.common.AppProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 검사 기록을 로컬 JSON 파일로 읽고 쓴다.
 * 파일명은 정책정의서에 따라 "내담자명-내담자코드-파일ID.json"(이름이 없으면 "내담자코드-파일ID.json").
 */
@Component
public class ExamStorage {
    private final Path dir;
    private final ObjectMapper mapper;

    public ExamStorage(AppProperties props) {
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
        try {
            return mapper.readValue(Files.readString(pathOf(fileName), StandardCharsets.UTF_8), ExamDocument.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void write(String fileName, ExamDocument doc) {
        doc.setUpdatedAt(LocalDateTime.now().withNano(0).toString());
        Path target = pathOf(fileName);
        Path tmp = target.resolveSibling(fileName + ".tmp");
        try {
            Files.writeString(tmp, mapper.writeValueAsString(doc), StandardCharsets.UTF_8);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void delete(String fileName) {
        try {
            Files.deleteIfExists(pathOf(fileName));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

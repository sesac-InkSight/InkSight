package com.inksight.coding;

import com.inksight.common.AppProperties;
import com.inksight.exam.ExamDocument;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 정확도 기록(AI 부호화 기능 개발 기획서 8-2). 반응을 확정할 때마다 AI 초안과 확정값을 한 줄씩 남긴다.
 * 부호만 저장하고 반응 원문은 저장하지 않는다. 형식: JSON Lines(data/accuracy-log.jsonl)
 */
@Component
public class AccuracyLog {
    private static final Logger log = LoggerFactory.getLogger(AccuracyLog.class);
    private final Path file;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public AccuracyLog(AppProperties props) {
        this.file = Path.of(props.storagePath(), "accuracy-log.jsonl").toAbsolutePath().normalize();
    }

    public synchronized void record(ExamDocument doc, ExamDocument.Response r) {
        ExamDocument.Coding c = r.getCoding();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("at", LocalDateTime.now().withNano(0).toString());
        row.put("examId", doc.getId());
        row.put("responseNo", r.getNo());
        row.put("card", r.getCard());
        row.put("aiCode", c.getAiCode());
        row.put("finalCode", c.getCode());
        row.put("locationBy", "program");
        row.put("confidence", c.getConfidence());
        row.put("ruleIssues", c.getRuleIssues() == null ? 0 : c.getRuleIssues().size());
        row.put("aiModel", c.getAiModel());
        row.put("promptVersion", c.getPromptVersion());
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, mapper.writeValueAsString(row) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            log.warn("정확도 기록을 남기지 못했습니다", e);
        }
    }
}

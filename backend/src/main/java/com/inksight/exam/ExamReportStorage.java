package com.inksight.exam;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 보고서 DB 저장 및 복원 (#97).
 * 기존 ExamDocument.Report 형식을 유지한다.
 */
@Service
public class ExamReportStorage {

    private final ExamReportRepository repository;
    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private final ObjectMapper mapper = JSON;

    public ExamReportStorage(ExamReportRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Optional<ExamDocument.Report> find(long examId) {
        return repository.findByExamId(examId)
                .map(this::toDocument);
    }

    /** 저장된 보고서 행 번호. 보고서가 없으면 null */
    @Transactional(readOnly = true)
    public Long idOf(long examId) {
        return repository.findByExamId(examId).map(ExamReport::getId).orElse(null);
    }

    /** 보고서 내용의 해시. 근거가 없는 것(null)과 빈 근거는 DB에서 구분되지 않으므로 같게 본다 */
    static String hash(ExamDocument.Report r) {
        List<Object> all = new ArrayList<>(Arrays.asList(
                r.getAiDraft(), r.getText(), r.isConfirmed(), r.getAiModel(), r.getPromptVersion()));
        if (r.getBasis() != null) {
            r.getBasis().forEach((k, v) -> all.addAll(Arrays.asList(k, v)));
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(JSON.writeValueAsString(all).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Transactional
    public void save(ExamFile exam, ExamDocument.Report report) {
        if (report == null) {
            repository.deleteByExamId(exam.getId());
            return;
        }

        ExamReport row = repository.findByExamId(exam.getId())
                .orElseGet(ExamReport::new);

        row.setExam(exam);
        row.setAiDraft(report.getAiDraft());
        row.setText(report.getText());
        row.setBasis(report.getBasis() == null
                ? null
                : mapper.writeValueAsString(report.getBasis()));
        row.setConfirmed(report.isConfirmed());
        row.setAiModel(report.getAiModel());
        row.setPromptVersion(report.getPromptVersion());

        repository.save(row);
    }

    private ExamDocument.Report toDocument(ExamReport row) {
        ExamDocument.Report report = new ExamDocument.Report();

        report.setAiDraft(row.getAiDraft());
        report.setText(row.getText());

        Map<String, String> basis = row.getBasis() == null
                ? new LinkedHashMap<>()
                : mapper.readValue(
                        row.getBasis(),
                        new TypeReference<Map<String, String>>() {}
                );

        report.setBasis(basis);
        report.setConfirmed(row.isConfirmed());
        report.setAiModel(row.getAiModel());
        report.setPromptVersion(row.getPromptVersion());

        return report;
    }
}
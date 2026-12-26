package com.inksight.ocr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;

/** 불러오기: 문서는 사진과 같은 작업 흐름을 타되, 그대로 AI 서버에 넘기고 읽고 나면 원본을 지운다. */
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ocrdocument;MODE=MySQL")
class OcrDocumentImportTest {
    @Autowired MockMvc mvc;
    @Autowired OcrService service;
    @Autowired OcrJobRepository jobs;
    @Autowired ExamService exams;
    @MockitoBean OcrAi ai;

    @Test
    void documentIsReadAsDocumentAndTheOriginalIsDeleted() throws Exception {
        OcrTestAccounts.signUp(mvc, "ROLE_USER");
        long exam = exams.create(new CreateExamRequest("D-" + System.nanoTime(), null, "2026-12-26")).getId();
        byte[] body = "I | 박쥐".getBytes(StandardCharsets.UTF_8);
        when(ai.readDocument(any(), eq("docx"))).thenReturn(new OcrAi.Result("{\"cards\":[]}", "m", 1L, 1L));

        OcrJob job = service.create(exam, new MockMultipartFile("file", "기록.DOCX", "application/octet-stream", body), true);
        OcrService direct = AopTestUtils.getUltimateTargetObject(service); // @Async를 거치지 않고 바로 실행한다
        direct.run(job.getId(), null);

        verify(ai).readDocument(eq(body), eq("docx"));
        assertThat(jobs.findById(job.getId()).orElseThrow().getStatus()).isEqualTo(OcrStatus.DONE);
        assertThat(Path.of(job.getImagePath())).doesNotExist();
    }
}

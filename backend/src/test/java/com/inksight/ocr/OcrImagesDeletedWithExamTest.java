package com.inksight.ocr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamFileRepository;
import com.inksight.exam.ExamService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;

/** 검사가 없어지면(삭제·탈퇴) 그 검사의 사진 파일도 바로 지운다. 24시간 정리를 기다리지 않는다. */
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ocrimages;MODE=MySQL")
class OcrImagesDeletedWithExamTest {
    @Autowired MockMvc mvc;
    @Autowired OcrJobRepository jobs;
    @Autowired ExamService exams;
    @Autowired ExamFileRepository files;
    @TempDir Path dir;

    private long exam() {
        return exams.create(new CreateExamRequest("I-" + System.nanoTime(), null, "2026-12-26")).getId();
    }

    private Path photo(long examId) throws IOException {
        Path path = Files.createTempFile(dir, "photo", ".jpg");
        OcrJob job = new OcrJob();
        job.setExam(files.findById(examId).orElseThrow());
        job.setImagePath(path.toString());
        job.setStatus(OcrStatus.DONE);
        jobs.save(job);
        return path;
    }

    @Test
    void deletingAnExamDeletesOnlyItsPhotos() throws Exception {
        MockHttpSession me = OcrTestAccounts.signUp(mvc, "ROLE_USER");
        long gone = exam();
        Path first = photo(gone);
        Path second = photo(gone);
        Path other = photo(exam());

        mvc.perform(delete("/api/exams/" + gone).with(csrf()).session(me)).andExpect(status().is2xxSuccessful());

        assertThat(first).doesNotExist();
        assertThat(second).doesNotExist();
        assertThat(other).exists();
    }

    @Test
    void withdrawingDeletesPhotosOfEveryExam() throws Exception {
        MockHttpSession me = OcrTestAccounts.signUp(mvc, "ROLE_USER");
        Path first = photo(exam());
        Path second = photo(exam());

        mvc.perform(delete("/api/account/withdraw").with(csrf()).session(me).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"test1234\"}")).andExpect(status().isOk());

        assertThat(first).doesNotExist();
        assertThat(second).doesNotExist();
    }
}

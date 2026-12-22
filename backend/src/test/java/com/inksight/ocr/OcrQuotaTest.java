package com.inksight.ocr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:ocrquota;MODE=MySQL", "inksight.ai.ocr-provider=dummy",
        "inksight.ocr-limit-per-account=2"})
@WithMockUser(roles = "USER")
class OcrQuotaTest {
    @Autowired MockMvc mvc;
    @Autowired ExamService exams;

    @Test
    void countsUsesAndRefundsAndZeroMeansUnlimited() {
        OcrQuota q = new OcrQuota(2);
        q.use("a");
        q.use("a");
        q.use("b"); // 다른 계정은 따로 센다
        assertThatThrownBy(() -> q.use("a")).isInstanceOf(ApiException.class).hasMessageContaining("2회");
        q.refund("a");
        q.use("a");
        assertThat(q.used("a")).isEqualTo(2);

        OcrQuota free = new OcrQuota(0);
        for (int i = 0; i < 100; i++) {
            free.use("a");
        }
        assertThat(free.used("a")).isZero();
    }

    private void upload(long exam, byte[] bytes) throws Exception {
        mvc.perform(multipart("/api/ocr").with(csrf()).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "a.png", "image/png", bytes)));
    }

    @Test
    void thirdUploadIsRefusedAndStatusSaysSo() throws Exception {
        long exam = exams.create(new CreateExamRequest("Q-" + System.nanoTime(), null, "2026-12-13")).getId();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(50, 50, BufferedImage.TYPE_INT_ARGB), "png", o);
        byte[] png = o.toByteArray();

        upload(exam, png);
        upload(exam, new byte[] {1, 2, 3}); // 사진이 아니라서 거절되면 횟수를 쓰지 않는다
        mvc.perform(get("/api/ocr/status")).andExpect(jsonPath("$.used").value(1)).andExpect(jsonPath("$.limit").value(2));
        upload(exam, png);

        mvc.perform(multipart("/api/ocr").with(csrf()).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "a.png", "image/png", png)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("OCR_LIMIT_REACHED"));
        mvc.perform(get("/api/ocr/status")).andExpect(jsonPath("$.used").value(2));
    }

    @Autowired OcrQuota quota;

    @Test
    void whenAiTokensAreGoneStatusSaysSoAndUploadIsRefusedWithoutUsingTheCount() throws Exception {
        long exam = exams.create(new CreateExamRequest("X-" + System.nanoTime(), null, "2026-12-13")).getId();
        quota.markExhausted();
        try {
            mvc.perform(get("/api/ocr/status")).andExpect(jsonPath("$.available").value(false))
                    .andExpect(jsonPath("$.reason").value("AI_QUOTA_EXHAUSTED"));
            mvc.perform(multipart("/api/ocr").with(csrf()).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "a.png", "image/png", png())))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("AI_QUOTA_EXHAUSTED"));
            mvc.perform(get("/api/ocr/status")).andExpect(jsonPath("$.used").value(0));
        } finally {
            quota.clearExhausted();
        }
        mvc.perform(get("/api/ocr/status")).andExpect(jsonPath("$.reason").value("PROVIDER_OFF")); // 이 시험은 더미 모드라 풀리면 원래 이유로 돌아간다
    }

    private byte[] png() throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(50, 50, BufferedImage.TYPE_INT_ARGB), "png", o);
        return o.toByteArray();
    }

    @Test
    @WithAnonymousUser
    void loggedOutCannotUploadButStatusExplainsWhy() throws Exception {
        long exam = exams.create(new CreateExamRequest("L-" + System.nanoTime(), null, "2026-12-13")).getId();
        mvc.perform(multipart("/api/ocr").with(csrf()).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "a.png", "image/png", png())))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/ocr/status")).andExpect(status().isOk()).andExpect(jsonPath("$.reason").value("LOGIN_REQUIRED"));
    }

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void adminIsNotLimited() throws Exception {
        long exam = exams.create(new CreateExamRequest("A-" + System.nanoTime(), null, "2026-12-13")).getId();
        for (int i = 0; i < 4; i++) { // 한도(2)를 넘겨도 계속 받는다
            mvc.perform(multipart("/api/ocr").with(csrf()).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "a.png", "image/png", png())))
                    .andExpect(status().isAccepted());
        }
        mvc.perform(get("/api/ocr/status")).andExpect(jsonPath("$.limit").value(0)).andExpect(jsonPath("$.used").value(0));
    }
}

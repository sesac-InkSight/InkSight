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
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:ocrquota;MODE=MySQL", "inksight.ai.ocr-provider=dummy",
        "inksight.ocr-limit-per-account=2"})
@WithMockUser(roles = "USER")
class OcrQuotaTest {
    @Autowired MockMvc mvc;
    private org.springframework.mock.web.MockHttpSession here;

    @org.junit.jupiter.api.BeforeEach
    void account() throws Exception {
        here = OcrTestAccounts.signUp(mvc, "ROLE_USER");
    }

    @Autowired ExamService exams;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void consentIsRememberedPerAccount() throws Exception {
        here = OcrTestAccounts.signUpWithoutConsent(mvc, "ROLE_USER");
        long exam = exams.create(new CreateExamRequest("C-" + System.nanoTime(), null, "2026-12-27")).getId();
        mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam))
                        .file(new MockMultipartFile("file", "a.png", "image/png", png())))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OCR_CONSENT_REQUIRED"));
        mvc.perform(multipart("/api/ocr/import").with(csrf()).session(here).param("examId", String.valueOf(exam))
                        .file(new MockMultipartFile("file", "a.txt", "text/plain", "1. 박쥐".getBytes())))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("OCR_CONSENT_REQUIRED"));
        mvc.perform(get("/api/ocr/status").session(here)).andExpect(jsonPath("$.consented").value(false));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/ocr/consent").with(csrf()).session(here))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/ocr/status").session(here)).andExpect(jsonPath("$.consented").value(true));
    }

    @Test
    void usesSurviveARestart() {
        new OcrQuota(1, jdbc).use("account:restart", "run1");

        OcrQuota restarted = new OcrQuota(1, jdbc); // 서버를 다시 켠 것과 같다
        assertThat(restarted.used("account:restart")).isEqualTo(1);
        assertThatThrownBy(() -> restarted.use("account:restart", "run2")).isInstanceOf(ApiException.class).hasMessageContaining("1회");
    }

    @Test
    void withdrawingRemovesTheUsageRows() throws Exception {
        long exam = exams.create(new CreateExamRequest("W-" + System.nanoTime(), null, "2026-12-13")).getId();
        upload(exam, png());
        String key = "account:" + org.springframework.security.test.context.TestSecurityContextHolder.getContext().getAuthentication().getName();
        assertThat(quota.used(key)).isEqualTo(1);

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/account/withdraw").with(csrf()).session(here)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"password\":\"test1234\"}")).andExpect(status().isOk());

        assertThat(quota.used(key)).isZero(); // 탈퇴한 사람의 이메일이 남지 않는다
    }

    @Test
    void oneRunIsOneUseHoweverManyPhotos() {
        OcrQuota q = new OcrQuota(2, jdbc);
        for (int i = 0; i < 10; i++) {
            q.use("a", "run1");
        }
        assertThat(q.used("a")).isEqualTo(1);
        assertThatThrownBy(() -> q.use("a", "run1")).isInstanceOf(ApiException.class).hasMessageContaining("10장"); // 같은 번호를 돌려쓰지 못한다
        Runnable first = q.use("a", "run2");
        Runnable second = q.use("a", "run2");
        q.use("b", "run1"); // 다른 계정은 따로 센다
        assertThatThrownBy(() -> q.use("a", "run3")).isInstanceOf(ApiException.class).hasMessageContaining("2회");

        first.run(); // 그 번의 다른 사진이 남아 있으면 1회는 쓴 것이다
        assertThat(q.used("a")).isEqualTo(2);
        second.run(); // 한 장도 AI에 보내지 못했으면 돌려준다
        assertThat(q.used("a")).isEqualTo(1);

        q.use("a", null); // 번호가 없으면 한 장이 1회
        assertThat(q.used("a")).isEqualTo(2);

        OcrQuota free = new OcrQuota(0, jdbc);
        for (int i = 0; i < 100; i++) {
            free.use("free", null);
        }
        assertThat(free.used("free")).isZero();
    }

    @Test
    void uploadsOfOneRunCountOnce() throws Exception {
        long exam = exams.create(new CreateExamRequest("R-" + System.nanoTime(), null, "2026-12-13")).getId();
        for (int i = 0; i < 3; i++) {
            mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam)).param("batch", "run1")
                            .file(new MockMultipartFile("file", "a.png", "image/png", png())))
                    .andExpect(status().isAccepted());
        }
        mvc.perform(get("/api/ocr/status").session(here)).andExpect(jsonPath("$.used").value(1));
    }

    @Test
    void documentsOfOneRunCountOnce() throws Exception {
        long exam = exams.create(new CreateExamRequest("I-" + System.nanoTime(), null, "2026-12-13")).getId();
        for (int i = 0; i < 3; i++) {
            mvc.perform(multipart("/api/ocr/import").with(csrf()).session(here).param("examId", String.valueOf(exam)).param("batch", "run1")
                            .file(new MockMultipartFile("file", "a.txt", "text/plain", "I".getBytes())))
                    .andExpect(status().isAccepted());
        }
        mvc.perform(get("/api/ocr/status").session(here)).andExpect(jsonPath("$.used").value(1));
    }

    private void upload(long exam, byte[] bytes) throws Exception {
        mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "a.png", "image/png", bytes)));
    }

    @Test
    void thirdUploadIsRefusedAndStatusSaysSo() throws Exception {
        long exam = exams.create(new CreateExamRequest("Q-" + System.nanoTime(), null, "2026-12-13")).getId();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(50, 50, BufferedImage.TYPE_INT_ARGB), "png", o);
        byte[] png = o.toByteArray();

        upload(exam, png);
        upload(exam, new byte[] {1, 2, 3}); // 사진이 아니라서 거절되면 횟수를 쓰지 않는다
        mvc.perform(get("/api/ocr/status").session(here)).andExpect(jsonPath("$.used").value(1)).andExpect(jsonPath("$.limit").value(2));
        upload(exam, png);

        mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "a.png", "image/png", png)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("OCR_LIMIT_REACHED"));
        mvc.perform(get("/api/ocr/status").session(here)).andExpect(jsonPath("$.used").value(2));
    }

    @Autowired OcrQuota quota;

    @Test
    void whenAiTokensAreGoneStatusSaysSoAndUploadIsRefusedWithoutUsingTheCount() throws Exception {
        long exam = exams.create(new CreateExamRequest("X-" + System.nanoTime(), null, "2026-12-13")).getId();
        quota.markExhausted();
        try {
            mvc.perform(get("/api/ocr/status").session(here)).andExpect(jsonPath("$.available").value(false))
                    .andExpect(jsonPath("$.reason").value("AI_QUOTA_EXHAUSTED"));
            mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "a.png", "image/png", png())))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("AI_QUOTA_EXHAUSTED"));
            mvc.perform(get("/api/ocr/status").session(here)).andExpect(jsonPath("$.used").value(0));
        } finally {
            quota.clearExhausted();
        }
        mvc.perform(get("/api/ocr/status").session(here)).andExpect(jsonPath("$.reason").value("PROVIDER_OFF")); // 이 시험은 더미 모드라 풀리면 원래 이유로 돌아간다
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
        TestSecurityContextHolder.clearContext(); // 검사는 가입한 계정으로 만들고, 요청은 로그인하지 않은 채로 보낸다
        mvc.perform(multipart("/api/ocr").with(csrf()).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "a.png", "image/png", png())))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/ocr/status")).andExpect(status().isOk()).andExpect(jsonPath("$.reason").value("LOGIN_REQUIRED"));
    }

    @Test
    void adminIsNotLimited() throws Exception {
        TestSecurityContextHolder.setAuthentication(new org.springframework.security.authentication.TestingAuthenticationToken(
                TestSecurityContextHolder.getContext().getAuthentication().getName(), null, "ROLE_ADMIN"));
        long exam = exams.create(new CreateExamRequest("A-" + System.nanoTime(), null, "2026-12-13")).getId();
        for (int i = 0; i < 4; i++) { // 한도(2)를 넘겨도 계속 받는다
            mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "a.png", "image/png", png())))
                    .andExpect(status().isAccepted());
        }
        mvc.perform(get("/api/ocr/status").session(here)).andExpect(jsonPath("$.limit").value(0)).andExpect(jsonPath("$.used").value(0));
    }
}

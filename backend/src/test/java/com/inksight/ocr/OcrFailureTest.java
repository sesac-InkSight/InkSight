package com.inksight.ocr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.security.test.context.support.WithMockUser;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ocrfail;MODE=MySQL")
@AutoConfigureMockMvc
@WithMockUser(roles = "USER") // 사진 읽기는 로그인한 사람만 쓴다
class OcrFailureTest {
    @Autowired
    MockMvc mvc;
    private org.springframework.mock.web.MockHttpSession here;

    @org.junit.jupiter.api.BeforeEach
    void account() throws Exception {
        here = OcrTestAccounts.signUp(mvc, "ROLE_USER");
    }

    @Autowired
    ExamService exams;
    @Autowired
    OcrQuota quota;
    @MockitoBean
    OcrAi ai;

    @Test
    void userFacingReasonIsKeptButOtherErrorsAreHidden() throws Exception {
        long exam = exams.create(new CreateExamRequest("F-" + System.nanoTime(), null, "2026-12-13")).getId();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB), "png", o);

        Mockito.doThrow(new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "한 장에 반응이 너무 많아 끝까지 읽지 못했습니다."))
                .when(ai).read(Mockito.any());
        assertThat(errorOf(exam, o.toByteArray())).isEqualTo("한 장에 반응이 너무 많아 끝까지 읽지 못했습니다.");

        Mockito.doThrow(new IllegalStateException("secret detail")).when(ai).read(Mockito.any());
        assertThat(errorOf(exam, o.toByteArray())).doesNotContain("secret").contains("오류");
    }

    @Test
    void countIsGivenBackOnlyWhenAiWasNotCalled() throws Exception {
        long exam = exams.create(new CreateExamRequest("R-" + System.nanoTime(), null, "2026-12-25")).getId();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB), "png", o);

        Mockito.doThrow(new ApiException(HttpStatus.BAD_GATEWAY, OcrQuota.AI_NOT_CALLED, "연결하지 못했습니다."))
                .when(ai).read(Mockito.any());
        errorOf(exam, o.toByteArray());
        assertThat(used()).isZero();

        Mockito.doThrow(new ApiException(HttpStatus.BAD_GATEWAY, "AI가 사진을 읽지 못했습니다.")).when(ai).read(Mockito.any());
        errorOf(exam, o.toByteArray());
        assertThat(used()).isEqualTo(1);

        Mockito.doThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, OcrQuota.PROVIDER_EXHAUSTED, OcrQuota.EXHAUSTED_MESSAGE))
                .when(ai).read(Mockito.any());
        errorOf(exam, o.toByteArray());
        quota.clearExhausted(); // 다른 시험의 업로드가 막히지 않게
        assertThat(used()).isEqualTo(1);
    }

    private int used() throws Exception {
        return JsonMapper.builder().build().readTree(mvc.perform(get("/api/ocr/status").session(here)).andReturn()
                .getResponse().getContentAsString()).get("used").asInt();
    }

    private String errorOf(long exam, byte[] png) throws Exception {
        var res = mvc.perform(multipart("/api/ocr").with(csrf()).session(here).param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "a.png", "image/png", png)))
                .andReturn().getResponse().getContentAsString();
        long id = JsonMapper.builder().build().readTree(res).get("id").asLong();
        for (int i = 0; i < 50; i++) {
            Thread.sleep(100);
            var n = JsonMapper.builder().build().readTree(mvc.perform(get("/api/ocr/" + id).session(here)).andReturn().getResponse().getContentAsString());
            if (n.get("status").asString().equals("FAILED")) {
                return n.get("error").asString();
            }
        }
        throw new AssertionError("not failed");
    }
}

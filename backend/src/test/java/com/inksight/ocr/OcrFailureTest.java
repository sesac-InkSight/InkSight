package com.inksight.ocr;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.inksight.common.ApiException;
import com.inksight.account.AccountService;
import com.inksight.admin.AdminUserRepository;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ocrfail;MODE=MySQL")
@WithMockUser(username = "clinician@inksight.test")
@AutoConfigureMockMvc
class OcrFailureTest {
    private static final String LOGIN = "clinician@inksight.test";
    @Autowired AccountService accounts;
    @Autowired AdminUserRepository users;

    @BeforeEach
    void createClinician() {
        if (users.findByLoginId(LOGIN).isEmpty()) {
            accounts.signup(LOGIN, "test-password-123", null);
        }
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ExamService exams;
    @MockitoBean
    OcrAi ai;

    @Test
    void userFacingReasonIsKeptButOtherErrorsAreHidden() throws Exception {
        long exam = exams.create(new CreateExamRequest("F-" + System.nanoTime())).getId();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB), "png", o);

        Mockito.doThrow(new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "한 장에 반응이 너무 많아 끝까지 읽지 못했습니다."))
                .when(ai).read(Mockito.any());
        assertThat(errorOf(exam, o.toByteArray())).isEqualTo("한 장에 반응이 너무 많아 끝까지 읽지 못했습니다.");

        Mockito.doThrow(new IllegalStateException("secret detail")).when(ai).read(Mockito.any());
        assertThat(errorOf(exam, o.toByteArray())).doesNotContain("secret").contains("오류");
    }

    private String errorOf(long exam, byte[] png) throws Exception {
        var res = mvc.perform(multipart("/api/ocr").param("examId", String.valueOf(exam)).file(new MockMultipartFile("file", "a.png", "image/png", png)).with(csrf()))
                .andReturn().getResponse().getContentAsString();
        long id = JsonMapper.builder().build().readTree(res).get("id").asLong();
        for (int i = 0; i < 50; i++) {
            Thread.sleep(100);
            var n = JsonMapper.builder().build().readTree(mvc.perform(get("/api/ocr/" + id)).andReturn().getResponse().getContentAsString());
            if (n.get("status").asString().equals("FAILED")) {
                return n.get("error").asString();
            }
        }
        throw new AssertionError("not failed");
    }
}

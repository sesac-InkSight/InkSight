package com.inksight.ocr;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.testSecurityContext;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/** 다른 계정의 검사·사진 읽기 작업에는 접근할 수 없다. */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:ocrown;MODE=MySQL", "inksight.ai.ocr-provider=dummy",
        "inksight.ocr-limit-per-account=0"})
@AutoConfigureMockMvc
class OcrOwnershipTest {
    @Autowired MockMvc mvc;
    @Autowired ExamService exams;

    private String email;

    private MockHttpSession signUp() throws Exception {
        TestSecurityContextHolder.clearContext(); // 앞 사람의 로그인 상태가 남아 있으면 새 세션이 무효가 된다
        email = UUID.randomUUID().toString().substring(0, 8) + "@hospital.com";
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}")).andExpect(status().isOk());
        var login = new TestingAuthenticationToken(email, null, "ROLE_USER");
        TestSecurityContextHolder.setAuthentication(login);
        mvc.perform(post("/api/ocr/consent").with(csrf()).session(session)).andExpect(status().isNoContent());
        TestSecurityContextHolder.setAuthentication(login); // 요청이 끝나면 지워지므로 다시 둔다
        return session;
    }

    private static byte[] png() throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(30, 10, BufferedImage.TYPE_INT_ARGB), "png", o);
        return o.toByteArray();
    }

    @Test
    void anotherAccountCannotTouchMyExamOrJobs() throws Exception {
        MockHttpSession owner = signUp();
        String ownerEmail = email;
        long exam = exams.create(new CreateExamRequest("OWN-" + System.nanoTime(), null, "2026-12-13")).getId();
        String res = mvc.perform(multipart("/api/ocr").with(csrf()).session(owner).param("examId", String.valueOf(exam))
                        .file(new MockMultipartFile("file", "a.png", "image/png", png())))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        long job = JsonMapper.builder().build().readTree(res).get("id").asLong();

        MockHttpSession other = signUp();
        mvc.perform(get("/api/ocr/" + job).with(testSecurityContext()).session(other)).andExpect(status().isForbidden());
        mvc.perform(get("/api/ocr/" + job + "/image").with(testSecurityContext()).session(other)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/ocr/" + job).with(csrf()).session(other)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/ocr").with(csrf()).session(other).param("examId", String.valueOf(exam)))
                .andExpect(status().isForbidden());
        mvc.perform(multipart("/api/ocr").with(csrf()).session(other).param("examId", String.valueOf(exam))
                        .file(new MockMultipartFile("file", "a.png", "image/png", png())))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/ocr/confirm").with(csrf()).session(other).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobIds\":[" + job + "],\"cards\":[{\"cardNo\":1,\"responses\":[]}]}"))
                .andExpect(status().isForbidden());

        // 주인은 그대로 쓸 수 있다
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(ownerEmail, null, "ROLE_USER"));
        mvc.perform(get("/api/ocr/" + job).with(testSecurityContext()).session(owner)).andExpect(status().isOk());
    }

    @Test
    void anotherAccountCannotWriteMyRecordThroughTheBody() throws Exception {
        MockHttpSession owner = signUp();
        long exam = exams.create(new CreateExamRequest("REC-" + System.nanoTime(), null, "2026-12-13")).getId();

        MockHttpSession other = signUp();
        String body = "{\"examId\":" + exam + ",\"responses\":[],\"baseVersion\":0}";
        mvc.perform(post("/api/record").with(csrf()).session(other).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/record/submit").with(csrf()).session(other).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/record/words").with(csrf())
                        .session(other).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"examId\":" + exam + ",\"words\":[{\"from\":\"a\",\"to\":\"b\"}]}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/record").param("examId", String.valueOf(exam)).with(testSecurityContext()).session(other))
                .andExpect(status().isForbidden());
    }
}

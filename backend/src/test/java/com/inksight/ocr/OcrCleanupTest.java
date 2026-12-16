package com.inksight.ocr;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.account.AccountService;
import com.inksight.admin.AdminUserRepository;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ocrcleanup;MODE=MySQL")
@WithMockUser(username = "clinician@inksight.test")
@AutoConfigureMockMvc
class OcrCleanupTest {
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
    @Autowired
    OcrJobRepository jobs;
    @Autowired
    OcrService service;
    @MockitoBean
    OcrAi ai;

    private long upload() throws Exception {
        long exam = exams.create(new CreateExamRequest("C-" + System.nanoTime())).getId();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB), "png", o);
        var res = mvc.perform(multipart("/api/ocr").param("examId", String.valueOf(exam))
                        .file(new MockMultipartFile("file", "a.png", "image/png", o.toByteArray())).with(csrf()))
                .andReturn().getResponse().getContentAsString();
        return JsonMapper.builder().build().readTree(res).get("id").asLong();
    }

    private void waitFor(long id, String state) throws Exception {
        for (int i = 0; i < 50; i++) {
            String now = JsonMapper.builder().build().readTree(
                    mvc.perform(get("/api/ocr/" + id)).andReturn().getResponse().getContentAsString()).get("status").asString();
            if (now.equals(state)) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("not " + state);
    }

    private Path imageOf(long id) {
        return Path.of(jobs.findById(id).orElseThrow().getImagePath());
    }

    @Test
    void failedJobImageIsDeleted() throws Exception {
        Mockito.doThrow(new IllegalStateException("boom")).when(ai).read(Mockito.any());
        long id = upload();
        waitFor(id, "FAILED");
        assertThat(imageOf(id)).doesNotExist();
    }

    @Test
    void confirmedJobImageIsDeletedButDoneImageIsKeptUntilThen() throws Exception {
        Mockito.doReturn(new OcrAi.Result("{\"cards\":[]}", "m", 1L, 1L)).when(ai).read(Mockito.any());
        long id = upload();
        waitFor(id, "DONE");
        assertThat(imageOf(id)).exists();
        mvc.perform(post("/api/ocr/confirm").with(csrf()).contentType("application/json")
                        .content("{\"jobIds\":[" + id + "],\"cards\":[{\"cardNo\":1,\"responses\":[{\"responseText\":\"나비\",\"inquiryText\":\"\"}]}]}"))
                .andExpect(status().isOk());
        assertThat(imageOf(id)).doesNotExist();
    }

    @Test
    void staleImagesAreSweptAndFreshOnesKept() throws Exception {
        Mockito.doReturn(new OcrAi.Result("{\"cards\":[]}", "m", 1L, 1L)).when(ai).read(Mockito.any());
        long id = upload();
        waitFor(id, "DONE");
        Path fresh = imageOf(id);
        Path old = fresh.resolveSibling("old-test.jpg");
        Files.write(old, new byte[] {1});
        Files.setLastModifiedTime(old, FileTime.from(Instant.now().minus(Duration.ofDays(3))));

        assertThat(service.deleteStaleImages(Duration.ofHours(24))).isGreaterThanOrEqualTo(1); // 개발 폴더에 오래 남은 파일이 있으면 그것도 지운다
        assertThat(old).doesNotExist();
        assertThat(fresh).exists();
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void imageIsNotDeletedUntilTheTransactionCommits() throws Exception {
        long id = upload(); // 이 테스트의 트랜잭션 안에서 작업과 파일이 만들어진다(끝나면 롤백)
        Path image = imageOf(id);
        assertThat(image).exists();

        SecurityContextHolder.setContext(TestSecurityContextHolder.getContext());
        service.discard(id);

        assertThat(jobs.existsById(id)).isFalse(); // 같은 트랜잭션에서는 작업이 지워진 것으로 보이지만
        assertThat(image).exists(); // 커밋 전이라 파일은 그대로다(롤백되면 작업도 파일도 남는다)
        Files.deleteIfExists(image);
    }
}

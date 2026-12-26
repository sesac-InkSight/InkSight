package com.inksight.ocr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamFileRepository;
import com.inksight.exam.ExamService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ocrqueue;MODE=MySQL")
class OcrQueueTest {
    @Autowired
    OcrService service;
    @Autowired
    OcrJobRepository jobs;
    @Autowired
    ExamService exams;
    @Autowired
    ExamFileRepository files;
    @Autowired
    OcrQuota quota;
    @Autowired
    MockMvc mvc;
    @MockitoBean
    OcrAi ai;

    @BeforeEach
    void empty() {
        jobs.deleteAll();
    }

    private long exam() {
        return exams.create(new CreateExamRequest("W-" + System.nanoTime(), null, "2026-12-26")).getId();
    }

    private OcrJob job(long examId, OcrStatus status) {
        OcrJob j = new OcrJob();
        j.setExam(files.findById(examId).orElseThrow());
        j.setImagePath("none.jpg");
        j.setStatus(status);
        return jobs.save(j);
    }

    @Test
    void uploadIsRefusedWhileTheQueueIsFull() throws Exception {
        OcrTestAccounts.signUp(mvc, "ROLE_USER"); // 업로드는 검사 주인만 할 수 있다
        long busy = exam();
        for (int i = 0; i < OcrService.MAX_WAITING - 1; i++) {
            job(busy, OcrStatus.PENDING);
        }
        job(busy, OcrStatus.RUNNING); // 읽는 중인 것은 대기열에 세지 않는다
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(50, 50, BufferedImage.TYPE_INT_RGB), "png", png);
        MockMultipartFile photo = new MockMultipartFile("file", "a.png", "image/png", png.toByteArray());

        long mine = exam();
        service.create(mine, photo); // 마지막 한 자리

        assertThatThrownBy(() -> service.create(mine, photo))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE))
                .hasMessageContaining("잠시 뒤");
    }

    @Test
    void jobAlreadyFailedWhileWaitingIsSkippedAndTheCountIsRefunded() {
        OcrJob j = job(exam(), OcrStatus.FAILED);
        Runnable refund = quota.use("account:waiter", "run1");
        OcrService direct = AopTestUtils.getUltimateTargetObject(service); // @Async를 거치지 않고 바로 실행한다

        direct.run(j.getId(), refund);

        verifyNoInteractions(ai);
        assertThat(jobs.findById(j.getId()).orElseThrow().getStatus()).isEqualTo(OcrStatus.FAILED);
        assertThat(quota.used("account:waiter")).isZero();
    }
}

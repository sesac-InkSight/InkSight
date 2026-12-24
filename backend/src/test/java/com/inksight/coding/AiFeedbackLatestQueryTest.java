package com.inksight.coding;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** 반응마다 마지막 줄만 DB가 골라 주는지, 통계용 조회가 가린 원문을 비워 두는지 확인한다. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:feedbacklatest;MODE=MySQL")
class AiFeedbackLatestQueryTest {
    @Autowired AiFeedbackRepository repo;

    private void save(Long codingId, long exam, int no, String code) {
        AiFeedback f = new AiFeedback();
        f.setExamId(exam);
        f.setCodingId(codingId);
        f.setCardNo(1);
        f.setResponseNo(no);
        f.setCode(code);
        f.setAiCode("Wo Fo A");
        f.setResponseMasked("가린 원문");
        repo.save(f);
    }

    @Test
    void keepsOnlyLastRowPerResponse() {
        save(11L, 1, 1, "Wo Fo A");      // 같은 coding_id: 마지막 줄만 남는다
        save(11L, 1, 1, "Wo F- A");
        save(null, 2, 1, "Wo Fo A");     // coding_id가 없으면 (검사, 반응 번호)로 묶는다
        save(null, 2, 1, "Wo F- Ad");
        save(null, 2, 2, "Wo Fo A");     // 다른 반응 번호는 따로 센다

        LocalDate today = LocalDate.now();
        var start = today.atStartOfDay();
        var end = today.plusDays(1).atStartOfDay();
        List<AiFeedback> slim = repo.latestSlim(start, end);

        assertThat(slim).extracting(AiFeedback::getCode).containsExactlyInAnyOrder("Wo F- A", "Wo F- Ad", "Wo Fo A");
        assertThat(slim).allSatisfy(f -> assertThat(f.getResponseMasked()).isNull());
        assertThat(repo.latest(start, end)).hasSize(3)
                .allSatisfy(f -> assertThat(f.getResponseMasked()).isEqualTo("가린 원문"));
    }
}

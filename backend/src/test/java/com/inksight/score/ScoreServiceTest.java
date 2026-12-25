package com.inksight.score;

import com.inksight.coding.CodingService;
import com.inksight.common.ApiException;
import com.inksight.exam.CodedExams;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDtos;
import com.inksight.exam.ExamService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:scoretest;MODE=MySQL")
@AutoConfigureMockMvc
public class ScoreServiceTest {
    @Autowired private ScoreService scoreService;
    @Autowired private ExamSummaryRepository summaryRepository;

    @Autowired private ExamService examService;
    @Autowired private CodingService codingService;

    @Test
    @DisplayName("ExamSummaryDto 엔티티 사이의 변환")
    void examSummaryDtoTest() {
        ExamDocument doc = makeDocument();
        long id = doc.getId();

        ExamSummaryDto dto =  makeSummary(id);

        // 1. DTO -> 엔티티
        ExamSummary summary = dto.toEntity();
        assertEquals(id, summary.getExam().getId());
        assertNotNull(summary.getSpecialIndices());

        // 2. 엔티티 -> DTO
        ExamSummaryDto newDto = ExamSummaryDto.from(summary);
        assertEquals(id, newDto.getExamId());
        assertNotNull(newDto.getLocation().get("DQ"));
        assertEquals(3, ((Map<String, Integer>)newDto.getLocation().get("DQ")).get("+"));

    }

    @Test
    @DisplayName("요약표 수정 테스트")
    void saveOverrides() {
        ExamDocument doc = makeDocument();
        long id = doc.getId();
        makeSummary(id);

        ExamSummaryDto overrides = new ExamSummaryDto();

        // 형식에 맞지 않는 수정을 하려고 하면 ApiException(BadRequest) 가 던져진다.
        Map<String, Object> ideation = Map.of("Lv2", "aaa"); // 잘못된 변경값
        overrides.setIdeation(ideation);

        assertThrows(ApiException.class,
            () -> scoreService.saveOverrides(id, overrides));

        ExamSummaryDto result1 = ExamSummaryDto.from(summaryRepository.findByExamId(id));
        assertNotEquals(ideation.get("Lv2"), result1.getIdeation().get("Lv2"));

        // 형식에 맞게 수정하면 수정된다.
        ideation = Map.of("Lv2", 2);
        overrides.setIdeation(ideation);

        scoreService.saveOverrides(id, overrides);

        ExamSummaryDto result2 = ExamSummaryDto.from(summaryRepository.findByExamId(id));
        assertEquals(ideation.get("Lv2"), result2.getIdeation().get("Lv2"));
    }

    @Test
    @DisplayName("저장한 뒤에도 직접 고친 칸을 알 수 있고, 계산값으로 되돌릴 수 있다")
    void overriddenCellsAreKnownAndCanBeReset() {
        long id = makeDocument().getId();
        Object calculatedR = makeSummary(id).getCore().get("R");

        ExamSummaryDto overrides = new ExamSummaryDto();
        overrides.setCore(Map.of("R", 25));
        // 화면은 비율 칸의 고치지 않은 쪽도 함께 보낸다. 값이 같으면 고친 것이 아니다
        overrides.setMediation(Map.of("XA%", 0.5));
        ExamDocument saved = scoreService.saveOverrides(id, overrides);

        assertEquals(List.of("core.R", "mediation.XA%"), saved.getSummary().getOverridden());
        assertEquals(saved.getSummary().getOverridden(), examService.get(id).getSummary().getOverridden());

        ExamDocument reset = scoreService.resetSummary(id, saved.getRecordVersion());

        assertEquals(List.of(), reset.getSummary().getOverridden());
        assertEquals(calculatedR, examService.get(id).getSummary().getCore().get("R"));
        assertEquals(calculatedR, ExamSummaryDto.from(summaryRepository.findByExamId(id)).getCore().get("R"));
        assertThrows(ApiException.class, () -> scoreService.resetSummary(id, saved.getRecordVersion()), "옛 번호");
    }

    private ExamSummaryDto makeSummary(long id) {
        CodedExams.save(examService, id, new ArrayList<>(List.of(
            response(1, "I", "Wo Fo A P 1.0"),
            response(2, "II", "D+ Mpo (2) A P 3.0 FABCOM1"),
            response(3, "III", "D+ FC- Hd,Cg 3.0 PHR"),
            response(4, "IV", "Wo F- Xy 5.5"),
            response(5, "V", "Wo Fo A P 1.0 PSV"),
            response(6, "VI", "Do Fu Bt"),
            response(7, "VII", "W+ Mpo (H),Cg 1.0 GHR"),
            response(8, "VIII", "Do FCo Bt"),
            response(9, "IX", "Ddo Fu (2) Ad"),
            response(10, "X", "Do Mpu (2) Hd GHR"))));
        ExamDocument s = codingService.confirmAll(id);

        return s.getSummary();
    }

    private static ExamDocument.Response response(int no, String card, String code) {
        ExamDocument.Response r = new ExamDocument.Response();
        r.setId("r" + no);
        r.setNo(no);
        r.setCard(card);
        r.setResponse("반응 " + no);
        r.setInquiry("질문 " + no);
        ExamDocument.Coding c = new ExamDocument.Coding();
        c.setAiCode(code);
        c.setCode(code);
        c.setConfirmed(true);
        r.setCoding(c);
        return r;
    }

    private ExamDocument makeDocument() {
        ExamDocument doc = examService.create(new ExamDtos.CreateExamRequest("S-" + System.nanoTime(), null, "2026-12-18"));
        ExamDocument.Response r = new ExamDocument.Response();
        r.setNo(1);
        r.setCard("I");
        r.setResponse("나비");
        doc.getResponses().add(r);

        return doc;
    }
}

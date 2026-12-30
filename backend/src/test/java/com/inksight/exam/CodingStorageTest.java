package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.inksight.common.ApiException;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** 부호화 결과는 검사 JSON 파일이 아니라 exam_coding에 저장한다(#84) */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:codingstorage;MODE=MySQL")
class CodingStorageTest {
    @Autowired ExamService exams;
    @Autowired ExamStorage storage;
    @Autowired ExamFileRepository files;
    @Autowired JdbcTemplate jdbc;

    private static ExamDocument.Response response(ExamDocument.Coding coding) {
        ExamDocument.Response r = new ExamDocument.Response();
        r.setCard("I");
        r.setResponse("박쥐");
        r.setInquiry("날개");
        r.setCoding(coding);
        return r;
    }

    private static ExamDocument.Coding fullCoding() {
        ExamDocument.Alternative a = new ExamDocument.Alternative();
        a.setField("det");
        a.setValue("FMa");
        ExamDocument.Coding c = new ExamDocument.Coding();
        c.setLocation("D");
        c.setAreaCodes(List.of("D1", "D2"));
        c.setSpaceCandidate(true);
        c.setLocationUncertain(true);
        c.setAiCode("Do Fo A");
        c.setCode("Do Fu A");
        c.setEvidence("날개가 있어서");
        c.setConfidence(0.72);
        c.setUncertainFields(List.of("det"));
        c.setAlternatives(List.of(a));
        c.setRuleIssues(List.of("형태질: 표의 박쥐와 다름"));
        c.setStatus("확인 필요");
        c.setAiModel("gpt-6.1-terra");
        c.setPromptVersion("7");
        c.setResponseMasked("박쥐");
        c.setReasonMasked("날개");
        return c;
    }

    private long codedExam() {
        long id = exams.create(new CreateExamRequest("CS-" + System.nanoTime(), null, "2026-12-23")).getId();
        CodedExams.save(exams, id, new ArrayList<>(List.of(response(fullCoding()), response(null))));
        return id;
    }

    @Test
    void everyCodingFieldComesBackFromTheDatabase() {
        ExamDocument read = exams.get(codedExam());
        assertThat(read.getState()).isEqualTo(ExamState.ENCODING);
        assertThat(read.getResponses()).hasSize(2);
        assertThat(read.getResponses().get(0).getCoding()).isEqualTo(fullCoding());
        assertThat(read.getResponses().get(0).getResponse()).isEqualTo("박쥐");
        assertThat(read.getResponses().get(1).getCoding()).isNull();
    }

    @Test
    void clientWordsAreEncryptedAndTheFileHasNoCodings() {
        long id = codedExam();
        Map<String, Object> row = jdbc.queryForList(
                "select * from exam_coding where exam_id = ? order by response_no", id).getFirst();
        assertThat(row.get("code")).isEqualTo("Do Fu A");
        for (String column : List.of("evidence", "rule_issue_list", "response_masked", "reason_masked")) {
            assertThat((String) row.get(column)).as(column).startsWith("enc:v1:");
        }
        assertThat(storage.read(files.findById(id).orElseThrow().getFileName()).getResponses()).isEmpty();
    }

    @Test
    void goingBackToTheRecordClearsCodings() {
        long id = codedExam();
        exams.reopenRecord(id);
        assertThat(exams.get(id).getResponses()).hasSize(2).allMatch(r -> r.getCoding() == null);
        assertThat(jdbc.queryForObject(
                "select count(*) from exam_coding where exam_id = ? and (code is not null or confirmed is not null)",
                Integer.class, id)).isZero();
    }

    @Test
    void codingsAreNotSavedWhenTheRecordChangedMeanwhile() {
        long id = exams.create(new CreateExamRequest("CS-" + System.nanoTime(), null, "2026-12-23")).getId();
        exams.saveResponses(id, new ArrayList<>(List.of(response(null))));
        ExamDocument analyzing = exams.get(id); // 분석이 읽어 간 기록
        exams.replaceWords(id, List.<String[]>of(new String[] {"박쥐", "나비"})); // 행 번호는 그대로인데 글이 바뀜

        analyzing.getResponses().getFirst().setCoding(fullCoding());
        analyzing.setState(ExamState.ENCODING);
        assertThatThrownBy(() -> exams.save(analyzing)).isInstanceOf(ApiException.class);

        ExamDocument now = exams.get(id);
        assertThat(now.getState()).isEqualTo(ExamState.WRITING);
        assertThat(now.getResponses().getFirst().getResponse()).isEqualTo("나비");
        assertThat(now.getResponses().getFirst().getCoding()).isNull();
    }
}

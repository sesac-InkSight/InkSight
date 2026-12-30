package com.inksight.exam;

import java.util.List;

/** 시험용: 반응을 DB에 저장하고 미리 정한 부호를 붙여 부호 검토(ENCODING) 상태로 만든다 */
public final class CodedExams {
    private CodedExams() {}

    public static ExamDocument save(ExamService exams, long id, List<ExamDocument.Response> responses) {
        List<ExamDocument.Coding> codings = responses.stream().map(ExamDocument.Response::getCoding).toList();
        exams.saveResponses(id, responses); // 부호를 비우고 id를 DB 번호로 바꾼다
        ExamDocument doc = exams.get(id);
        for (int i = 0; i < codings.size(); i++) {
            doc.getResponses().get(i).setCoding(codings.get(i));
        }
        doc.setState(ExamState.ENCODING);
        exams.save(doc);
        return doc;
    }
}

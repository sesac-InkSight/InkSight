package com.inksight.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.account.AccountService;
import com.inksight.coding.AccuracyLog;
import com.inksight.coding.AiFeedbackRepository;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamFileRepository;
import com.inksight.exam.ExamService;
import com.inksight.inquiry.InquiryRepository;
import com.inksight.inquiry.InquiryService;
import com.inksight.notice.NoticeRepository;
import com.inksight.notice.NoticeService;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/** 검사 담당자, 공지·문의 작성자, 부호를 확정한 사람으로 로그인한 이용자의 user_id가 저장된다. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:recordowner;MODE=MySQL")
class RecordOwnerTest {
    @Autowired AccountService accounts;
    @Autowired ExamService exams;
    @Autowired ExamFileRepository examFiles;
    @Autowired NoticeService notices;
    @Autowired NoticeRepository noticeRows;
    @Autowired InquiryService inquiries;
    @Autowired InquiryRepository inquiryRows;
    @Autowired AccuracyLog accuracy;
    @Autowired AiFeedbackRepository feedback;

    @AfterEach
    void logout() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void loggedInUserIsStoredAsOwner() {
        // 이메일은 45자를 넘어도 된다(email 칸 255자)
        String email = "owner@" + "long-hospital-name.".repeat(3) + "example.test";
        Long userId = accounts.signup(email, "test1234", null).getId();
        SecurityContextHolder.getContext()
                .setAuthentication(UsernamePasswordAuthenticationToken.authenticated(email, null, List.of()));

        long exam = exams.create(new CreateExamRequest("OW-1", null, "2026-12-22")).getId();
        assertThat(examFiles.findById(exam).orElseThrow().getUserId()).isEqualTo(userId);

        long notice = notices.create(new NoticeService.NoticeRequest("제목", "본문", 2)).id();
        assertThat(noticeRows.findById(notice).orElseThrow().getUserId()).isEqualTo(userId);

        long inquiry = inquiries.create(new InquiryService.InquiryRequest("문의", null, null, null), java.util.List.of()).id();
        assertThat(inquiryRows.findById(inquiry).orElseThrow().getUserId()).isEqualTo(userId);

        accuracy.record(document(exam), response());
        var row = feedback.findAll().getFirst();
        assertThat(row.getUserId()).isEqualTo(userId);
        assertThat(row.getUncertainFields()).isEqualTo("[\"det\"]");
    }

    @Test
    void withoutLoginOwnerIsEmptyAndWriterIsShownAsAnonymous() {
        var item = inquiries.create(new InquiryService.InquiryRequest("문의", null, null, " "), java.util.List.of());
        assertThat(item.writer()).isEqualTo("익명");
        var saved = inquiryRows.findById(item.id()).orElseThrow();
        assertThat(saved.getUserId()).isNull();
        assertThat(saved.getWriter()).isNull();

        long exam = exams.create(new CreateExamRequest("OW-2", null, "2026-12-22")).getId();
        assertThat(examFiles.findById(exam).orElseThrow().getUserId()).isNull();
    }

    private static ExamDocument document(long id) {
        ExamDocument doc = new ExamDocument();
        doc.setId(id);
        return doc;
    }

    private static ExamDocument.Response response() {
        ExamDocument.Coding c = new ExamDocument.Coding();
        c.setCode("Wo Fo A");
        c.setAiCode("Wo Fo A");
        c.setUncertainFields(List.of("det"));
        ExamDocument.Response r = new ExamDocument.Response();
        r.setCard("I");
        r.setNo(1);
        r.setCoding(c);
        return r;
    }
}

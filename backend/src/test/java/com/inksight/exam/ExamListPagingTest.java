package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamDtos.ExamListItem;
import com.inksight.exam.ExamDtos.PageResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** 파일이 없는 행은 목록에서 빠지므로 쪽 수도 그것을 빼고 세야 한다("2건인데 1/2쪽" 방지) */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:examlistpaging;MODE=MySQL")
class ExamListPagingTest {
    @Autowired ExamService service;
    @Autowired ExamFileRepository files;
    @Autowired ExamStorage storage;

    @Test
    void pagesAreCountedWithoutRowsWhoseFileIsMissing() {
        String tag = "PG" + System.nanoTime();
        for (int i = 0; i < 12; i++) {
            service.create(new CreateExamRequest(tag + "-" + i, null, "2026-12-" + (10 + i)));
        }
        // 12건 중 10건은 파일을 지워 고아 행으로 만든다
        var mine = files.findAll().stream().filter(f -> f.getClientCode().startsWith(tag)).toList();
        mine.subList(0, 10).forEach(f -> storage.delete(f.getFileName()));

        PageResult<ExamListItem> p0 = service.list(tag, null, 0, 10);
        assertThat(p0.items()).hasSize(2);
        assertThat(p0.totalItems()).isEqualTo(2);
        assertThat(p0.totalPages()).isEqualTo(1);
        assertThat(service.list(tag, null, 1, 10).items()).isEmpty(); // 범위를 벗어난 쪽도 오류 없이 빈 목록
    }

    @Test
    void realPagingStillWorks() {
        String tag = "PW" + System.nanoTime();
        for (int i = 0; i < 12; i++) {
            service.create(new CreateExamRequest(tag + "-" + i, null, "2026-11-" + (10 + i)));
        }
        assertThat(service.list(tag, null, 0, 10).items()).hasSize(10);
        PageResult<ExamListItem> p1 = service.list(tag, null, 1, 10);
        assertThat(p1.items()).hasSize(2);
        assertThat(p1.totalPages()).isEqualTo(2);
    }
}

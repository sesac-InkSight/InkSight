package com.inksight.exam;

import static org.assertj.core.api.Assertions.assertThat;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

/** 검사를 지우거나 이름을 고칠 때 옛 기록 파일은 DB 변경이 커밋된 뒤에 지운다. 롤백되면 파일이 남는다. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:examdeleteorder;MODE=MySQL")
@AutoConfigureMockMvc
class ExamDeleteOrderTest {
    @Autowired ExamService service;
    @Autowired com.inksight.exam.ExamTrashService trash;
    @Autowired ExamFileRepository files;
    @Autowired ExamStorage storage;
    @Autowired MockMvc mvc;
    @Autowired TransactionTemplate tx;

    private long newExam() throws Exception {
        String email = java.util.UUID.randomUUID().toString().substring(0, 8) + "@hospital.com";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/account/signup")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                .session(new org.springframework.mock.web.MockHttpSession())
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"test1234\",\"agreeTerms\":true,\"agreePrivacy\":true}"));
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(email, null, "ROLE_USER"));
        return service.create(new CreateExamRequest("DEL-" + System.nanoTime(), null, "2026-12-23")).getId();
    }

    @Test
    void fileIsKeptWhenTheDeleteRollsBackAndRemovedAfterCommit() throws Exception {
        long id = newExam();
        String name = files.findById(id).orElseThrow().getFileName();

        tx.executeWithoutResult(s -> {
            service.delete(id);
            assertThat(storage.exists(name)).isTrue(); // 커밋 전에는 파일이 그대로다
            s.setRollbackOnly();
        });
        assertThat(files.existsById(id)).isTrue();
        assertThat(storage.exists(name)).isTrue();

        service.delete(id);
        assertThat(files.existsById(id)).isFalse();
        assertThat(storage.exists(name)).isTrue(); // 휴지통에 있는 동안은 파일을 남긴다
        trash.purge(id);
        assertThat(storage.exists(name)).isFalse();
    }

    @Test
    void oldFileIsKeptWhenTheRenameRollsBackAndRemovedAfterCommit() throws Exception {
        long id = newExam();
        String old = files.findById(id).orElseThrow().getFileName();

        tx.executeWithoutResult(s -> {
            service.update(id, new ExamDtos.UpdateExamRequest(null, "새이름", null));
            assertThat(storage.exists(old)).isTrue(); // 커밋 전에는 옛 파일이 그대로다
            s.setRollbackOnly();
        });
        assertThat(files.findById(id).orElseThrow().getFileName()).isEqualTo(old);
        assertThat(storage.exists(old)).isTrue();

        service.update(id, new ExamDtos.UpdateExamRequest(null, "새이름", null));
        assertThat(storage.exists(files.findById(id).orElseThrow().getFileName())).isTrue();
        assertThat(storage.exists(old)).isFalse();
    }
}

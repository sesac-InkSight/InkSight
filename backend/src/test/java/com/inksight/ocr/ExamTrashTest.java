package com.inksight.ocr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamTrashService;
import com.inksight.exam.ExamService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;

/** 지운 검사는 휴지통에 남고, 되살리거나 완전히 지울 수 있다. */
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:examtrash;MODE=MySQL")
class ExamTrashTest {
    @Autowired MockMvc mvc;
    @Autowired ExamService exams;
    @Autowired ExamTrashService trash;
    @Autowired JdbcTemplate jdbc;
    private MockHttpSession me;
    private org.springframework.security.core.Authentication login;

    @BeforeEach
    void signUp() throws Exception {
        me = OcrTestAccounts.signUp(mvc, "ROLE_USER");
        login = TestSecurityContextHolder.getContext().getAuthentication();
    }

    private long exam(String code) {
        TestSecurityContextHolder.setAuthentication(login); // 요청이 끝나면 지워지므로 다시 둔다
        return exams.create(new CreateExamRequest(code, null, "2026-12-27")).getId();
    }

    private void remove(long id) throws Exception {
        mvc.perform(delete("/api/exams/" + id).with(csrf()).session(me)).andExpect(status().isNoContent());
    }

    private int rows(long id) {
        return jdbc.queryForObject("select count(*) from exam where exam_id = ?", Integer.class, id);
    }

    @Test
    void deletedExamIsHiddenAndCanBeRestored() throws Exception {
        long id = exam("T-1");
        remove(id);

        mvc.perform(get("/api/record").param("examId", String.valueOf(id)).session(me)).andExpect(status().isNotFound());
        mvc.perform(get("/api/exams").session(me)).andExpect(jsonPath("$.totalItems").value(0));
        mvc.perform(get("/api/trash").session(me)).andExpect(jsonPath("$[0].id").value(id));

        mvc.perform(post("/api/trash/" + id + "/restore").with(csrf()).session(me)).andExpect(status().isNoContent());
        mvc.perform(get("/api/record").param("examId", String.valueOf(id)).session(me)).andExpect(status().isOk());
        mvc.perform(get("/api/trash").session(me)).andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void restoreIsRefusedWhenTheClientCodeIsTaken() throws Exception {
        long old = exam("T-2");
        remove(old);
        exam("T-2");
        mvc.perform(post("/api/trash/" + old + "/restore").with(csrf()).session(me)).andExpect(status().isConflict());
    }

    @Test
    void purgeRemovesTheRowAndOthersCannotTouchIt() throws Exception {
        long id = exam("T-3");
        remove(id);
        MockHttpSession other = OcrTestAccounts.signUp(mvc, "ROLE_USER");
        mvc.perform(post("/api/trash/" + id + "/restore").with(csrf()).session(other)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/trash/" + id).with(csrf()).session(other)).andExpect(status().isForbidden());
        assertThat(rows(id)).isOne();

        TestSecurityContextHolder.setAuthentication(login);
        mvc.perform(delete("/api/trash/" + id).with(csrf()).session(me)).andExpect(status().isNoContent());
        assertThat(rows(id)).isZero();
    }

    @Test
    void onlyExamsOlderThan30DaysArePurgedAutomatically() throws Exception {
        long old = exam("T-4");
        long recent = exam("T-5");
        remove(old);
        remove(recent);
        jdbc.update("update exam set deleted_at = dateadd('DAY', -31, deleted_at) where exam_id = ?", old);

        trash.purgeExpired();

        assertThat(rows(old)).isZero();
        assertThat(rows(recent)).isOne();
    }

    @Test
    void withdrawingAlsoRemovesTrashedExams() throws Exception {
        long id = exam("T-6");
        remove(id);
        String file = jdbc.queryForObject("select file_name from exam where exam_id = ?", String.class, id);
        mvc.perform(delete("/api/account/withdraw").with(csrf()).session(me).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"test1234\"}")).andExpect(status().isOk());
        assertThat(rows(id)).isZero();
        assertThat(java.nio.file.Path.of(props.storagePath(), "exams", file)).doesNotExist();
    }

    @Autowired com.inksight.common.AppProperties props;
}

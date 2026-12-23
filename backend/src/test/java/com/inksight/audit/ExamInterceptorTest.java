package com.inksight.audit;

import com.inksight.coding.CodingService;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDtos;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:examinterceptortest;MODE=MySQL")
@AutoConfigureMockMvc
public class ExamInterceptorTest {
    @Autowired private MockMvc mvc;
    @Autowired private ExamService examService;
    @Autowired private CodingService codingService;
    private MockHttpSession here;

    /** 회원가입 후 로그인 세션 */
    private void signUp() throws Exception {
        String email = UUID.randomUUID().toString().substring(0, 5) + "@hospital.com";
        here = new MockHttpSession();
        mvc.perform(post("/api/account/signup").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + email + "\",\"password\":\"" + "test1234" + "\"}")).andExpect(status().isOk());

        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(email, null, "ROLE_USER"));
    }

    @Test
    @DisplayName("존재하지 않는 검사 접근 - 404")
    void notExistExamTest() throws Exception {
        signUp();

        mvc.perform(post("/api/exams/9978/analysis").with(csrf()).session(here))
            .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("로그인하지 않고 접근 - 401")
    void unAuthorizedTest() throws Exception {
        long id = examService.create(new ExamDtos.CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        mvc.perform(post("/api/exams/" + id + "/analysis").with(csrf()))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("권한 없는 파일에 접근 - 403, 0개")
    void forbiddenTest() throws Exception {
        long id = examService.create(new ExamDtos.CreateExamRequest("T-" + System.nanoTime(), null, "2026-12-11")).getId();
        signUp();

        mvc.perform(post("/api/exams/" + id + "/analysis").with(csrf()).session(here))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/exams").session(here))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    @DisplayName("정상적인 조회")
    void examAuthTest() throws Exception {
        signUp();
        long id = summaryExam("examAuthTest-001");

        mvc.perform(get("/api/exams").session(here))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1));
        mvc.perform(get("/api/analysis").session(here).param("examId", String.valueOf(id)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("ENCODING"))
            .andExpect(jsonPath("$.responses[0].coding").isNotEmpty());
    }

    /** 검사표 완료된 검사 생성 */
    private long summaryExam(String code) throws Exception {
        long id = examService.create(new ExamDtos.CreateExamRequest(code, null, "2026-12-17")).getId();
        ExamDocument doc = examService.get(id);
        doc.setResponses(new ArrayList<>(List.of(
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
        doc.setState(ExamState.ENCODING);
        examService.save(doc);
        return id;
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
}

package com.inksight.account;

import com.inksight.exam.ExamCodingRepository;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamStorage;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.UUID;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.mockito.Mockito.doThrow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:withdrawtest;MODE=MySQL")
@AutoConfigureMockMvc
public class WithdrawTest {
    private static final String PASSWORD = "test1234";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ExamService exams;
    @Autowired
    private ExamCodingRepository codings;
    @MockitoSpyBean
    private ExamStorage storage;
    @Autowired
    private AccountService accounts;
    @Autowired
    private TransactionTemplate tx;

    private String email;
    private MockHttpSession here;

    @BeforeEach
    void signUpAndLogin() throws Exception {
        email = UUID.randomUUID().toString().substring(0, 8) + "@hospital.com";
        // 가입하면 바로 로그인된다. 이후 요청은 가짜 인증 없이 이 세션만으로 인증한다
        here = sessionOf(signUp(new MockHttpSession()).andExpect(status().isOk()));
    }

    @Test
    @DisplayName("탈퇴하면 모든 기기의 세션이 끊기고 그 계정으로 로그인할 수 없다")
    void withdrawDeletesAccountAndSessions() throws Exception {
        long id = createExam("W-" + System.nanoTime());
        MockHttpSession other = sessionOf(login().andExpect(status().isOk())); // 다른 기기
        // 탈퇴 전에는 두 세션 모두 쓸 수 있다
        getRecord(here, id).andExpect(status().isOk());
        getRecord(other, id).andExpect(status().isOk());

        withdraw(PASSWORD).andExpect(status().isOk());

        assertTrue(here.isInvalid());
        getRecord(here, id).andExpect(status().isUnauthorized());
        getRecord(other, id).andExpect(status().isUnauthorized());
        login().andExpect(status().is4xxClientError());
        // 계정이 지워졌으므로 같은 이메일로 다시 가입할 수 있다
        signUp(new MockHttpSession()).andExpect(status().isOk());
    }

    @Test
    @DisplayName("비밀번호가 틀리면 400이고 계정과 세션은 그대로다")
    void wrongPasswordKeepsAccount() throws Exception {
        withdraw("wrong1234").andExpect(status().isBadRequest());

        assertFalse(here.isInvalid());
        // 계정이 남아 있으므로 같은 이메일로는 가입할 수 없다
        signUp(new MockHttpSession()).andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("검사 기록이 있는 회원이 탈퇴하면 기록과 로컬 파일도 함께 삭제된다")
    void withdrawDeletesExamRecords() throws Exception {
        String clientCode = "W-" + System.nanoTime();
        long id = createExam(clientCode);
        String fileName = ExamStorage.fileNameOf(null, clientCode, id);
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\"}]}"))
            .andExpect(status().isOk());
        assertEquals(1, codings.countByExamId(id));
        assertTrue(storage.exists(fileName));

        withdraw(PASSWORD).andExpect(status().isOk());

        assertEquals(0, codings.countByExamId(id));
        assertFalse(storage.exists(fileName));
    }

    @Test
    @DisplayName("탈퇴가 커밋되지 않으면 검사 파일은 남고 계속 저장할 수 있다")
    void failedWithdrawKeepsExamFiles() throws Exception {
        String clientCode = "W-" + System.nanoTime();
        long id = createExam(clientCode);
        String fileName = ExamStorage.fileNameOf(null, clientCode, id);

        tx.executeWithoutResult(status -> {
            accounts.withdraw(email, PASSWORD);
            status.setRollbackOnly(); // 마지막 DB 저장이 실패한 것과 같다
        });

        assertTrue(storage.exists(fileName));
        here = sessionOf(login().andExpect(status().isOk()));
        mvc.perform(post("/api/record").with(csrf()).session(here).contentType(MediaType.APPLICATION_JSON)
                .content("{\"examId\":" + id + ",\"responses\":[{\"card\":\"I\",\"response\":\"나비\"}]}"))
            .andExpect(status().isOk());
    }

    @Test
    @DisplayName("탈퇴가 롤백되면 검사 파일은 남는다")
    void rolledBackWithdrawKeepsFiles() {
        String clientCode = "W-" + System.nanoTime();
        String fileName = ExamStorage.fileNameOf(null, clientCode, createExam(clientCode));

        tx.executeWithoutResult(s -> {
            accounts.withdraw(email, PASSWORD);
            s.setRollbackOnly();
        });

        assertTrue(storage.exists(fileName));
    }

    @Test
    @DisplayName("파일 하나를 지우지 못해도 탈퇴는 끝나고 나머지 파일은 지운다")
    void oneFailedFileDeleteDoesNotStopTheRest() throws Exception {
        String codeA = "W-" + System.nanoTime();
        String fileA = ExamStorage.fileNameOf(null, codeA, createExam(codeA));
        String codeB = "W-" + System.nanoTime();
        String fileB = ExamStorage.fileNameOf(null, codeB, createExam(codeB));
        doThrow(new UncheckedIOException(new IOException("disk"))).when(storage).delete(fileA);

        withdraw(PASSWORD).andExpect(status().isOk());

        assertFalse(storage.exists(fileB));
        login().andExpect(status().is4xxClientError());
    }

    /** 서비스를 직접 부를 때만 인증 정보를 넣고, 이후 요청에 섞이지 않도록 바로 비운다. */
    private long createExam(String clientCode) {
        TestSecurityContextHolder.setAuthentication(new TestingAuthenticationToken(email, null, "ROLE_USER"));
        try {
            return exams.create(new CreateExamRequest(clientCode, null, "2026-12-24")).getId();
        } finally {
            TestSecurityContextHolder.clearContext();
        }
    }

    private static MockHttpSession sessionOf(ResultActions result) {
        return (MockHttpSession) result.andReturn().getRequest().getSession();
    }

    private ResultActions getRecord(MockHttpSession session, long examId) throws Exception {
        return mvc.perform(get("/api/record").session(session).param("examId", String.valueOf(examId)));
    }

    private ResultActions login() throws Exception {
        return mvc.perform(post("/api/account/login").with(csrf()).session(new MockHttpSession())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\",\"agreeTerms\":true,\"agreePrivacy\":true}"));
    }

    private ResultActions signUp(MockHttpSession session) throws Exception {
        return mvc.perform(post("/api/account/signup").with(csrf()).session(session)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\",\"agreeTerms\":true,\"agreePrivacy\":true}"));
    }

    private ResultActions withdraw(String password) throws Exception {
        return mvc.perform(delete("/api/account/withdraw").with(csrf()).session(here)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"password\":\"" + password + "\"}"));
    }
}

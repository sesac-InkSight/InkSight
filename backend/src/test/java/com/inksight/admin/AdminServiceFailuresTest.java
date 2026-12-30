package com.inksight.admin;

import com.inksight.account.LoginGuard;
import com.inksight.account.SessionRevoker;
import com.inksight.common.ApiException;
import com.inksight.exam.ExamFileRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class AdminServiceFailuresTest {
    private static final String LOCKED = "여러 번 실패";
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4); // 시험이 느려지지 않게 빠른 해시
    private final AdminUserRepository repo = mock(AdminUserRepository.class);
    private final AdminService s = service("", false);
    private final ExecutorService pool = Executors.newFixedThreadPool(32);

    private AdminService service(String signupKey, boolean keyRequired) {
        return new AdminService(repo, encoder, mock(ExamFileRepository.class), signupKey, keyRequired, mock(SessionRevoker.class), mock(LoginGuard.class));
    }

    private void assertSignupRejected(AdminService service, String key, String message) {
        assertThatThrownBy(() -> service.signupFirst("first", "test1234", key, "1.1.1.1"))
                .isInstanceOf(ApiException.class).hasMessageContaining(message);
    }

    @Test
    void firstAdminNeedsTheSignupKey() {
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));

        assertSignupRejected(service("", true), "", "설정되어 있지 않아"); // 서버에 키가 없으면 아무도 못 만든다
        AdminService withKey = service("right-key", false);
        assertSignupRejected(withKey, null, "맞지 않습니다");
        assertThat(withKey.signupFirst("first", "test1234", "right-key", "1.1.1.1").getEmail()).isEqualTo("first");
        for (int i = 0; i < 3; i++) {
            assertSignupRejected(withKey, "wrong", "맞지 않습니다");
        }
        assertSignupRejected(withKey, "right-key", "여러 번 시도");
    }

    private void userKim() {
        AdminUser u = new AdminUser();
        u.setRole(AdminUser.ROLE_ADMIN);
        u.setEmail("kim");
        u.setPassword(encoder.encode("right-pass"));
        when(repo.findByEmail("kim")).thenReturn(Optional.of(u));
    }

    private void wrong(String id, String ip) {
        assertThatThrownBy(() -> s.authenticate(id, "wrong", ip)).isInstanceOf(ApiException.class);
    }

    private void assertLocked(String id, String pass, String ip) {
        assertThatThrownBy(() -> s.authenticate(id, pass, ip)).isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS))
                .hasMessageContaining(LOCKED);
    }

    @Test
    void anotherIpCannotLockTheRealUserOut() {
        userKim();
        for (int i = 0; i < 5; i++) {
            wrong("kim", "6.6.6.6"); // 공격자
        }

        assertLocked("kim", "right-pass", "6.6.6.6"); // 공격자의 IP에서는 잠긴다
        assertThat(s.authenticate("kim", "right-pass", "1.1.1.1")).isNotNull(); // 본인은 그대로 로그인된다
    }

    @Test
    void caseAndSpaceVariantsShareOneLockCounter() {
        userKim();
        String[] variants = {"kim", "KIM", "Kim", " kim", "kim "};
        for (String v : variants) {
            wrong(v, "6.6.6.6");
        }

        assertLocked("kim", "right-pass", "6.6.6.6");
    }

    @Test
    void oneIpTryingManyIdsIsBlocked() {
        userKim();
        for (int i = 0; i < 20; i++) {
            wrong("ghost" + i, "7.7.7.7");
        }

        assertLocked("kim", "right-pass", "7.7.7.7");
        assertThat(s.authenticate("kim", "right-pass", "1.1.1.1")).isNotNull();
    }

    @Test
    void manyIpsOnOneAccountEventuallyLockIt() {
        userKim();
        for (int i = 0; i < 50; i++) {
            wrong("kim", "9.9.9." + i);
        }

        assertLocked("kim", "right-pass", "1.1.1.1");
    }

    @Test
    void failedLoginsAreLoggedWithoutWhatWasTyped(CapturedOutput output) {
        for (int i = 0; i < 5; i++) {
            wrong("typed-secret", "6.6.6.6");
        }

        assertThat(output).contains("로그인 실패 role=ADMIN user_id=null ip=6.6.6.6", "로그인 실패(5분 잠금)")
                .doesNotContain("typed-secret", "wrong");
    }

    @Test
    void simultaneousGuessesDoNotSlipPastTheLimit() {
        userKim();

        long checked = IntStream.range(0, 100).mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                    try {
                        s.authenticate("kim", "wrong", "6.6.6.6");
                        return null;
                    } catch (ApiException e) {
                        return e.getStatus();
                    }
                }, pool)).toList().stream()
                .filter(f -> f.join() == HttpStatus.UNAUTHORIZED).count(); // 401은 비밀번호를 실제로 비교한 시도

        assertThat(checked).isEqualTo(5);
    }

    @Test
    void successfulLoginsDoNotUseUpTheIpLimit() {
        userKim();
        for (int i = 0; i < 19; i++) {
            wrong("ghost" + i, "7.7.7.7");
        }
        for (int i = 0; i < 3; i++) {
            assertThat(s.authenticate("kim", "right-pass", "7.7.7.7")).isNotNull();
        }

        wrong("ghost19", "7.7.7.7"); // 20번째 실패부터 잠긴다
        assertLocked("kim", "right-pass", "7.7.7.7");
    }

    @Test
    void trackedFailuresStayUnderTheCapWhenManyUnknownIdsAreTried() {
        s.maxTracked = 50;

        for (int i = 0; i < 500; i++) {
            wrong("ghost" + i, "8.8." + (i / 200) + "." + i); // IP도 계속 바꾼다
        }

        assertThat(s.trackedFailures()).isLessThanOrEqualTo(50);
    }
}

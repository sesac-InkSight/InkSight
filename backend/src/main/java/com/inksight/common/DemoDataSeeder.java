package com.inksight.common;

import com.inksight.account.AccountService;
import com.inksight.admin.AdminUser;
import com.inksight.admin.AdminUserRepository;
import com.inksight.exam.ExamDocument;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamRepository;
import com.inksight.exam.ExamService;
import com.inksight.exam.ExamStorage;
import com.inksight.exam.PendingExamService;
import com.inksight.inquiry.Inquiry;
import com.inksight.inquiry.InquiryRepository;
import com.inksight.inquiry.InquiryState;
import com.inksight.notice.Notice;
import com.inksight.notice.NoticeRepository;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 시연용 더미 공지 15개와 문의 15개. 표가 비어 있을 때만 한 번 넣는다.
 * 개발용 프로필에서 시연 상담자에게 기존 시연 검사를 연결하거나 새로 등록한다.
 */
@Component
@Profile({"h2", "local"})
@Order(10)
@ConditionalOnProperty(name = "inksight.demo-data", havingValue = "true")
public class DemoDataSeeder implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    /** 중요도, 며칠 전, 제목, 내용 */
    private static final Object[][] NOTICES = {
        {1, 0, "12월 10일(수) 밤 10시 서버 점검 안내", "12월 10일 밤 10시부터 30분 동안 서버를 점검합니다.\n점검 중에는 검사 기록 저장과 결과지 분석을 쓸 수 없습니다. 작성 중인 기록은 미리 저장해 주세요."},
        {1, 3, "부호 확정 후 구조적 요약이 비어 보이는 문제 수정", "부호를 모두 확정했는데 구조적 요약 일부 값이 0으로 보이던 문제를 고쳤습니다.\n해당 검사는 [다시 고치기] → [부호 확정]을 한 번 더 누르면 바르게 계산됩니다."},
        {2, 1, "내담자 개인정보 입력 주의 안내", "내담자 이름 칸은 선택 사항입니다. 기관 방침에 따라 코드(예: C-0010)만 쓰는 것을 권장합니다.\nAI에는 내담자 이름이 전달되지 않습니다."},
        {2, 5, "AI 부호 제안은 참고용입니다", "AI가 제안한 결정인·내용·특수점수는 초안입니다. 반응마다 [수락] 또는 [고쳐서 확정]을 눌러 직접 확정해 주세요.\n한꺼번에 수락하는 기능은 두지 않습니다."},
        {2, 8, "Word(.docx) 결과지 내려받기 기능 추가", "작성 완료된 검사는 내담자 리스트에서 바로 Word(.docx) 결과지를 내려받을 수 있습니다."},
        {2, 12, "형태질(FQ) 규칙 불일치 표시 안내", "프로그램이 형태질 표로 다시 확인한 값과 AI 제안이 다르면 '규칙 불일치'로 표시됩니다.\n표시된 반응은 원자료를 보고 직접 판단해 주세요."},
        {3, 2, "검사 기록 화면 단축키 안내", "검사 기록 화면에서 좌우 화살표 키로 이전·다음 카드로 이동할 수 있습니다.\n영역에 그린 원에는 그린 순서대로 1, 2, 3 번호가 붙습니다."},
        {3, 6, "문의하기 기능을 열었습니다", "불편한 점이나 바라는 기능은 위쪽 [문의하기]로 보내 주세요. 소속 병원을 고르지 않으면 익명으로 접수됩니다."},
        {3, 9, "내담자 리스트 검색 개선", "내담자 코드 일부를 입력해 검색할 수 있습니다. 단계별 필터도 함께 쓸 수 있습니다."},
        {3, 15, "브라우저 권장 환경", "Chrome, Edge 최신 버전을 권장합니다. 화면 너비 1280px 이상에서 가장 보기 좋습니다."},
        {3, 20, "보고서 초안 문체 조정", "AI 보고서 초안의 문장을 가설 형태(\"~일 가능성이 있다\")로 다듬었습니다. 진단명은 쓰지 않습니다."},
        {4, 4, "자주 묻는 질문: 반응 수가 14개 미만일 때", "반응 수가 14개 미만이면 구조적 요약 해석에 주의가 필요합니다. 화면에 안내 문구가 함께 표시됩니다."},
        {4, 11, "자주 묻는 질문: 검사 기록을 지우면 되살릴 수 있나요?", "지운 검사 기록은 되살릴 수 없습니다. 지우기 전에 꼭 확인해 주세요."},
        {4, 18, "참고 문헌 목록 업데이트", "부호화 규칙 확인에 쓴 참고 문헌 목록을 업데이트했습니다. 자세한 내용은 관리자에게 문의해 주세요."},
        {4, 25, "서비스 시범 운영을 시작합니다", "로르샤흐 검사 결과지 작성 서비스의 시범 운영을 시작합니다. 사용 중 의견을 문의하기로 보내 주시면 반영하겠습니다."},
    };

    /** 종류, 관련 기능, 작성(병원 또는 익명), 상태, 며칠 전, 내용 */
    private static final Object[][] INQUIRIES = {
        {"버그", "검사 기록", "서울대학교병원", InquiryState.WAITING, 0, "카드 영역에 원을 여러 개 그리면 번호가 가끔 겹쳐 보여요."},
        {"버그", "부호 검토", "익명", InquiryState.WAITING, 0, "부호를 고쳐서 확정한 뒤 새로고침하면 수정 전 값이 잠깐 보입니다."},
        {"건의", "구조적 요약", "세브란스병원", InquiryState.WAITING, 1, "구조적 요약 표에서 비율 항목에 기준 범위를 같이 보여 주면 좋겠습니다."},
        {"추가기능", "보고서 작성", "서울아산병원", InquiryState.IN_PROGRESS, 1, "보고서 초안을 기관 양식(머리말·꼬리말)에 맞춰 내려받을 수 있으면 좋겠어요."},
        {"버그", "Word 내려받기", "삼성서울병원", InquiryState.IN_PROGRESS, 2, "Word 파일을 한글(HWP)에서 열면 표 줄 간격이 넓어집니다."},
        {"건의", "내담자 리스트", "익명", InquiryState.WAITING, 2, "내담자 리스트를 검사일 순서로도 정렬할 수 있었으면 합니다."},
        {"추가기능", "검사 기록", "가톨릭대학교 서울성모병원", InquiryState.WAITING, 3, "질문 단계(Inquiry) 답변을 따로 적는 칸이 있으면 기록이 편할 것 같습니다."},
        {"기타", null, "익명", InquiryState.RESOLVED, 4, "사용 설명서나 짧은 안내 영상이 있나요?"},
        {"버그", "검사 기록", "고려대학교 안암병원", InquiryState.RESOLVED, 5, "카드 이미지가 처음 열 때 늦게 뜹니다."},
        {"건의", "부호 검토", "경희대학교병원", InquiryState.IN_PROGRESS, 6, "'규칙 불일치' 반응만 모아서 보는 필터가 있으면 좋겠습니다."},
        {"추가기능", "공지·문의", "익명", InquiryState.WAITING, 7, "문의에 대한 답변을 이메일로 받을 수 있으면 좋겠어요."},
        {"버그", "보고서 작성", "한양대학교병원", InquiryState.RESOLVED, 9, "보고서 저장 버튼을 두 번 누르면 오류 알림이 뜹니다."},
        {"건의", "검사 기록", "국립정신건강센터", InquiryState.RESOLVED, 12, "반응 시간(초)을 자동으로 재는 타이머가 있으면 좋겠습니다."},
        {"기타", "내담자 리스트", "서울특별시 보라매병원", InquiryState.WAITING, 14, "여러 PC에서 같은 내담자 기록을 볼 수 있나요?"},
        {"추가기능", "구조적 요약", "익명", InquiryState.IN_PROGRESS, 20, "이전 검사와 구조적 요약을 나란히 비교하는 화면이 필요합니다."},
    };

    /** 시연용 검사. 반응·질문 단계는 팀이 직접 지은 문장이고, 표시 위치는 카드 영역 지도로 계산했다 */
    private static final String DEMO_EXAMS = "data/demo-exams.json";
    private static final String DEMO_LOGIN = "demo@inksight.test";

    private final NoticeRepository notices;
    private final InquiryRepository inquiries;
    private final ExamRepository examRecords;
    private final ExamService exams;
    private final ExamStorage storage;
    private final PendingExamService pending;
    private final AdminUserRepository users;
    private final AccountService accounts;
    private final String demoPassword;

    public DemoDataSeeder(NoticeRepository notices, InquiryRepository inquiries,
                          ExamRepository examRecords, ExamService exams, ExamStorage storage, PendingExamService pending,
                          AdminUserRepository users, AccountService accounts,
                          @Value("${inksight.demo-password:}") String demoPassword) {
        this.notices = notices;
        this.inquiries = inquiries;
        this.examRecords = examRecords;
        this.exams = exams;
        this.storage = storage;
        this.pending = pending;
        this.users = users;
        this.accounts = accounts;
        this.demoPassword = demoPassword;
    }

    record DemoExam(String clientCode, String examDate, List<ExamDocument.Response> responses) {}

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        LocalDateTime now = LocalDateTime.now().withSecond(0).withNano(0);
        if (notices.count() == 0) {
            for (int k = 0; k < NOTICES.length; k++) {
                Object[] r = NOTICES[k];
                Notice n = new Notice();
                n.setPriority((Integer) r[0]);
                n.setCreatedAt(now.minusDays((Integer) r[1]).minusHours(k));
                n.setTitle((String) r[2]);
                n.setText((String) r[3]);
                notices.save(n);
            }
            log.info("시연용 공지 {}개를 넣었습니다.", NOTICES.length);
        }
        if (inquiries.count() == 0) {
            for (int k = 0; k < INQUIRIES.length; k++) {
                Object[] r = INQUIRIES[k];
                Inquiry i = new Inquiry();
                i.setCategory((String) r[0]);
                i.setTargetFunc((String) r[1]);
                i.setWriter((String) r[2]);
                i.setState((InquiryState) r[3]);
                i.setCreatedAt(now.minusDays((Integer) r[4]).minusHours(k));
                i.setText((String) r[5]);
                inquiries.save(i);
            }
            log.info("시연용 문의 {}개를 넣었습니다.", INQUIRIES.length);
        }
        seedExams();
    }

    /** 검사를 만들고 반응을 저장한 뒤 [검사 완료]까지 눌러 '검사 완료(부호화 전)' 상태로 둔다 */
    private void seedExams() {
        AdminUser owner = users.findByLoginId(DEMO_LOGIN).orElseGet(() -> demoPassword.isBlank()
                ? null : accounts.signup(DEMO_LOGIN, demoPassword, "InkSight 시연"));
        if (owner == null || !AdminUser.ROLE_USER.equals(owner.getRole())) {
            log.info("시연 상담자 계정이 확인되면 시연 검사를 연결합니다.");
            return;
        }
        var previous = SecurityContextHolder.getContext();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                owner.getLoginId(), null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        SecurityContextHolder.setContext(context);
        try (InputStream in = new ClassPathResource(DEMO_EXAMS).getInputStream()) {
            List<DemoExam> list = JsonMapper.builder().build().readValue(in, new TypeReference<List<DemoExam>>() {});
            int linked = 0;
            int created = 0;
            for (DemoExam e : list) {
                if (examRecords.existsByUserIdAndClientCode(owner.getId(), e.clientCode())) {
                    continue;
                }
                List<Long> candidates = pending.idsForCode(e.clientCode());
                if (!candidates.isEmpty()) {
                    for (long id : candidates) {
                        String path = ExamStorage.fileNameOf(id);
                        if (storage.exists(path) && sameResponses(storage.read(path).getResponses(), e.responses())
                                && pending.assign(id, owner)) {
                            linked++;
                        }
                    }
                    continue;
                }
                ExamDocument doc = exams.create(new CreateExamRequest(e.clientCode()));
                exams.saveResponses(doc.getId(), e.responses());
                exams.complete(doc.getId());
                created++;
            }
            log.info("시연 검사 {}건을 연결하고 {}건을 등록했습니다.", linked, created);
        } catch (Exception ex) {
            log.warn("시연 검사 연결을 마치지 못했습니다: {}", ex.getClass().getSimpleName());
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    private static boolean sameResponses(List<ExamDocument.Response> actual, List<ExamDocument.Response> expected) {
        if (actual.size() != expected.size() || expected.isEmpty()) {
            return false;
        }
        for (int i = 0; i < expected.size(); i++) {
            var a = actual.get(i);
            var b = expected.get(i);
            // 예전 시연 데이터는 저장하면서 순번을 새로 부여했다. 목록 순서와 세 필드를 비교한다.
            if (!Objects.equals(a.getCard(), b.getCard())
                    || !Objects.equals(a.getResponse(), b.getResponse())
                    || !Objects.equals(a.getInquiry(), b.getInquiry())) {
                return false;
            }
        }
        return true;
    }
}

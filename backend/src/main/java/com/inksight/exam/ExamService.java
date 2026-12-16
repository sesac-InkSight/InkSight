package com.inksight.exam;

import com.inksight.common.ApiException;
import org.springframework.http.HttpStatus;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamDtos.ExamListItem;
import com.inksight.exam.ExamDtos.PageResult;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import com.inksight.account.AccountService;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class ExamService {
    public static final List<String> CARDS = List.of("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X");

    private final ExamRepository repository;
    private final ExamStorage storage;
    private final ExamCodingRepository codings;
    private final AccountService accounts;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public ExamService(ExamRepository repository, ExamStorage storage, ExamCodingRepository codings, AccountService accounts) {
        this.repository = repository;
        this.storage = storage;
        this.codings = codings;
        this.accounts = accounts;
    }

    private static double clamp(double v) {
        return Math.clamp(v, 0, 1);
    }

    @Transactional
    public ExamDocument create(CreateExamRequest req) {
        Exam exam = new Exam();
        exam.setClientCode(req.clientCode().trim());
        exam.setUserId(ownerId());
        repository.save(exam);

        ExamDocument doc = new ExamDocument();
        doc.setId(exam.getId());
        doc.setClientCode(exam.getClientCode());
        doc.setCreatedAt(exam.getCreatedAt().withNano(0).toString());
        doc.setState(ExamState.WRITING);
        storage.write(ExamStorage.fileNameOf(exam.getId()), doc);
        return doc;
    }

    /**
     * 목록: DB 메타데이터 중 로컬에 파일이 있는 것만 보여준다(정책정의서 1장). 등록일 내림차순, 동률이면 검사 ID 역순.
     */
    @Transactional(readOnly = true)
    public PageResult<ExamListItem> list(String q, ExamState state, int page, int size) {
        String query = q == null || q.isBlank() ? null : q.trim();
        Page<Exam> result = repository.search(ownerId(), query, state,
                PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, 50),
                        Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));
        List<ExamListItem> items = new ArrayList<>();
        for (Exam f : result.getContent()) {
            if (!storage.exists(ExamStorage.fileNameOf(f.getId()))) {
                continue;
            }
            int count = f.getState().atLeast(ExamState.ENCODING)
                    ? storage.read(ExamStorage.fileNameOf(f.getId())).getResponses().size()
                    : (int) codings.countByExamId(f.getId());
            items.add(new ExamListItem(f.getId(), f.getClientCode(), f.getCreatedAt().withNano(0).toString(),
                    f.getState(), f.getState().getLabel(), count,
                    f.getUpdatedAt() == null ? null : f.getUpdatedAt().withNano(0).toString()));
        }
        return new PageResult<>(items, result.getNumber(), result.getSize(), result.getTotalElements(),
                result.getTotalPages());
    }

    /**
     * 검색창 추천어: 본인 검사의 내담자 코드 중 입력한 글자가 든 것. 글자로 시작하는 것을 앞에 둔다.
     */
    @Transactional(readOnly = true)
    public List<ExamDtos.Suggestion> suggest(String q, int limit) {
        String key = q == null ? "" : q.trim();
        if (key.isEmpty()) {
            return List.of();
        }
        int max = Math.clamp(limit, 1, 20);
        PageRequest page = PageRequest.of(0, max);
        List<ExamDtos.Suggestion> all = new ArrayList<>();
        repository.suggestCodes(ownerId(), key, page).forEach(t -> all.add(new ExamDtos.Suggestion(t, "code")));
        String lower = key.toLowerCase();
        // 검색어로 시작하는 코드를 먼저 보여준다(나머지 정렬은 기존 가나다·알파벳 순).
        all.sort((a, c) -> Boolean.compare(!a.text().toLowerCase().startsWith(lower), !c.text().toLowerCase().startsWith(lower)));
        return all.stream().limit(max).toList();
    }

    @Transactional(readOnly = true)
    public ExamDocument get(long id) {
        Exam f = requireOwnedExam(id);
        if (!storage.exists(ExamStorage.fileNameOf(f.getId()))) {
            throw ApiException.notFound("검사 파일을 찾을 수 없습니다. 로컬 데이터 폴더를 확인해 주세요.");
        }
        ExamDocument doc = storage.read(ExamStorage.fileNameOf(f.getId()));
        doc.setDownloadName(f.getFileName());
        doc.setCreatedAt(f.getCreatedAt().withNano(0).toString());
        doc.setUpdatedAt(f.getUpdatedAt() == null ? null : f.getUpdatedAt().withNano(0).toString());
        doc.setState(f.getState()); // 상태는 DB가 기준이다(JSON 파일은 늦게 갱신될 수 있다)
        doc.setRecordVersion(f.getRecordVersion());
        if (!f.getState().atLeast(ExamState.ENCODING)) {
            // 부호화 전에는 자동 저장한 반응이 DB(EXAM_CODING)에 있다. 부호화가 시작되면 JSON 파일이 기준이 된다.
            doc.setResponses(codings.findByExamIdOrderByCardNoAscResponseNoAsc(id).stream().map(this::toResponse).toList());
        }
        return doc;
    }

    private ExamDocument.Response toResponse(ExamCoding c) {
        ExamDocument.Response r = new ExamDocument.Response();
        r.setId(String.valueOf(c.getId()));
        r.setNo(c.getResponseNo());
        r.setCard(CARDS.get(c.getCardNo() - 1));
        r.setResponse(c.getResponse());
        r.setInquiry(c.getReason() == null ? "" : c.getReason());
        r.setWholeW(c.isWide());
        r.setRotation(c.getRotation());
        r.setMarks(c.getArea() == null ? new ArrayList<>()
                : mapper.readValue(c.getArea(), new TypeReference<>() {
        }));
        return r;
    }

    private ExamCoding toEntity(Exam exam, ExamDocument.Response r) {
        ExamCoding c = new ExamCoding();
        c.setExam(exam);
        c.setCardNo(CARDS.indexOf(r.getCard()) + 1);
        c.setResponseNo(r.getNo());
        c.setResponse(r.getResponse() == null ? "" : r.getResponse());
        c.setReason(r.getInquiry());
        c.setWide(r.isWholeW());
        c.setRotation(r.getRotation());
        c.setArea(mapper.writeValueAsString(r.getMarks()));
        return c;
    }

    /**
     * 자동 저장. 기록 중이거나 검사 완료 상태에서만 기록을 고칠 수 있다.
     */
    @Transactional
    public ExamDocument saveResponses(long id, List<ExamDocument.Response> responses) {
        return saveResponses(id, responses, null);
    }

    /**
     * 자동 저장(낙관적 잠금). baseVersion은 화면이 마지막으로 받은 기록 번호다. 그사이 다른 탭·화면에서 기록이 바뀌어
     * 번호가 다르면 덮어쓰지 않고 409(RECORD_CONFLICT)를 돌려준다. null이면 확인 없이 저장한다(서버 안에서 쓰는 경우).
     */
    @Transactional
    public ExamDocument saveResponses(long id, List<ExamDocument.Response> responses, Long baseVersion) {
        // 번호 확인과 올리기를 한 번의 UPDATE로 해서 동시에 온 두 요청 중 하나만 통과한다. 올린 뒤에 읽어야 새 번호가 담긴다
        bumpOwnedRecordVersion(id, baseVersion);
        ExamDocument doc = get(id);
        if (doc.getState().atLeast(ExamState.ENCODING)) {
            throw ApiException.conflict("결과지 분석을 시작한 검사는 기록을 고칠 수 없습니다.");
        }
        Set<String> ids = new HashSet<>();
        for (ExamDocument.Response r : responses) {
            if (!CARDS.contains(r.getCard())) {
                throw ApiException.badRequest("카드 번호가 올바르지 않습니다.");
            }
            if (r.getId() == null || r.getId().isBlank() || !ids.add(r.getId())) {
                r.setId(UUID.randomUUID().toString());
                ids.add(r.getId());
            }
            r.setCoding(null);
            r.setRotation(normalizeRotation(r.getRotation()));
            for (ExamDocument.Mark m : r.getMarks()) {
                m.setCenterX(clamp(m.getCenterX()));
                m.setCenterY(clamp(m.getCenterY()));
                m.setRadiusX(Math.min(Math.abs(m.getRadiusX()), 1));
                m.setRadiusY(Math.min(Math.abs(m.getRadiusY()), 1));
            }
        }
        List<ExamDocument.Response> sorted = new ArrayList<>(responses);
        // 카드 순서대로 정렬하되 같은 카드 안에서는 입력 순서를 유지한다
        sorted.sort(Comparator.comparingInt(a -> CARDS.indexOf(a.getCard())));
        for (int i = 0; i < sorted.size(); i++) {
            sorted.get(i).setNo(i + 1);
        }
        // 반응 전체를 DB에 통째로 덮어쓴다. JSON 파일에는 검사 완료·부호화 단계로 넘어갈 때 함께 기록한다.
        Exam f = requireOwnedExam(id);
        codings.deleteByExamId(id);
        List<ExamCoding> rows = sorted.stream().map(r -> toEntity(f, r)).toList();
        codings.saveAll(rows);
        f.setUpdatedAt(LocalDateTime.now());
        repository.save(f);
        for (int i = 0; i < rows.size(); i++) {
            sorted.get(i).setId(String.valueOf(rows.get(i).getId()));
        }
        doc.setResponses(sorted);
        return doc;
    }

    /**
     * 검사지 사진에서 읽어 검사자가 확인한 반응을 카드별로 해당 카드의 끝에 덧붙인다(기존 반응은 그대로 둔다).
     * 모두 한 번에 저장하고, 하나라도 잘못이면 아무것도 넣지 않는다. 영역 표시는 비워 둔다. 돌려주는 값은 새로 들어간 반응 수.
     */
    @Transactional
    public int appendResponses(long id, java.util.Map<Integer, List<String[]>> byCard) {
        ExamDocument doc = get(id);
        List<ExamDocument.Response> all = new ArrayList<>(doc.getResponses());
        int added = 0;
        for (var e : byCard.entrySet()) {
            int cardNo = e.getKey();
            if (cardNo < 1 || cardNo > CARDS.size()) {
                throw ApiException.badRequest("카드 번호가 올바르지 않습니다.");
            }
            for (String[] t : e.getValue()) {
                String text = t[0] == null ? "" : t[0].strip();
                if (text.isEmpty()) {
                    continue;
                }
                if (text.length() > 200) {
                    throw ApiException.badRequest("반응은 200자까지 입력할 수 있습니다.");
                }
                ExamDocument.Response r = new ExamDocument.Response();
                r.setCard(CARDS.get(cardNo - 1));
                r.setResponse(text);
                r.setInquiry(t[1] == null ? "" : t[1].strip());
                all.add(r);
                added++;
            }
        }
        if (added == 0) {
            throw ApiException.badRequest("추가할 반응이 없습니다.");
        }
        saveResponses(id, all, doc.getRecordVersion());
        return added;
    }

    /**
     * EXAM_CODING의 response·reason에서 from을 모두 to로 바꾼다(목록 순서대로). 바뀐 행 수를 돌려준다.
     */
    @Transactional
    public int replaceWords(long id, List<String[]> pairs) {
        bumpOwnedRecordVersion(id, null);
        Exam f = requireOwnedExam(id);
        if (f.getState().atLeast(ExamState.ENCODING)) {
            throw ApiException.conflict("결과지 분석을 시작한 검사는 기록을 고칠 수 없습니다.");
        }
        int changed = 0;
        for (ExamCoding c : codings.findByExamIdOrderByCardNoAscResponseNoAsc(id)) {
            String response = c.getResponse();
            String reason = c.getReason();
            for (String[] p : pairs) {
                if (p[0].isEmpty()) {
                    continue;
                }
                response = response.replace(p[0], p[1]);
                reason = reason == null ? null : reason.replace(p[0], p[1]);
            }
            if (response.length() > 200) {
                throw ApiException.badRequest("바꾼 반응이 200자를 넘습니다.");
            }
            if (!response.equals(c.getResponse()) || !java.util.Objects.equals(reason, c.getReason())) {
                c.setResponse(response);
                c.setReason(reason);
                changed++;
            }
        }
        if (changed > 0) {
            f.setUpdatedAt(LocalDateTime.now());
        }
        return changed;
    }

    /**
     * 반응 전체를 한 번에 받아 DB에 저장하고, 기록 중이면 검사 완료로 넘긴다.
     * JSON 파일에는 쓰지 않는다(부호화를 시작할 때 JSON 파일이 만들어진다).
     */
    @Transactional
    public ExamDocument submitRecord(long id, List<ExamDocument.Response> responses) {
        return submitRecord(id, responses, null);
    }

    @Transactional
    public ExamDocument submitRecord(long id, List<ExamDocument.Response> responses, Long baseVersion) {
        ExamDocument doc = saveResponses(id, responses, baseVersion);
        if (doc.getState() == ExamState.WRITING) {
            if (doc.getResponses().isEmpty()) {
                throw ApiException.badRequest("기록된 반응이 없습니다.");
            }
            Exam f = requireOwnedExam(id);
            f.setState(ExamState.EXAMINATION);
            repository.save(f);
            doc.setState(ExamState.EXAMINATION);
        }
        return doc;
    }

    @Transactional
    public void complete(long id) {
        ExamDocument doc = get(id);
        if (doc.getState() != ExamState.WRITING) {
            return;
        }
        if (doc.getResponses().isEmpty()) {
            throw ApiException.badRequest("기록된 반응이 없습니다.");
        }
        doc.setState(ExamState.EXAMINATION);
        save(doc);
    }

    /**
     * 결과지 분석을 시작한 뒤 검사 기록으로 돌아가 고칠 때 쓴다.
     * 기록이 바뀌면 AI 분석이 맞지 않으므로 부호·구조적 요약·보고서를 지우고 '검사 완료' 단계로 되돌린다.
     */
    @Transactional
    public ExamDocument reopenRecord(long id) {
        ExamDocument doc = get(id);
        if (!doc.getState().atLeast(ExamState.ENCODING)) {
            return doc;
        }
        doc.getResponses().forEach(r -> r.setCoding(null));
        doc.setSummary(null);
        doc.setReport(null);
        doc.setState(ExamState.EXAMINATION);
        save(doc);
        return doc;
    }

    @Transactional
    public void delete(long id) {
        Exam f = requireOwnedExam(id);
        storage.delete(ExamStorage.fileNameOf(f.getId()));
        repository.delete(f);
    }

    /**
     * 문서와 DB 상태를 함께 저장한다.
     */
    @Transactional
    public void save(ExamDocument doc) {
        Exam f = requireOwnedExam(doc.getId());
        f.setState(doc.getState());
        f.setUpdatedAt(LocalDateTime.now());
        repository.save(f);
        storage.write(ExamStorage.fileNameOf(f.getId()), doc);
    }

    public Exam requireOwnedExam(long id) {
        return repository.findByIdAndUserId(id, ownerId()).orElseThrow(() -> ApiException.notFound("검사를 찾을 수 없습니다."));
    }

    private void bumpOwnedRecordVersion(long id, Long baseVersion) {
        if (repository.bumpRecordVersion(id, ownerId(), baseVersion) != 0) {
            return;
        }
        requireOwnedExam(id);
        throw new ApiException(HttpStatus.CONFLICT, "RECORD_CONFLICT",
                "다른 탭이나 화면에서 이 검사 기록이 먼저 바뀌었습니다. 지금 화면의 내용은 저장하지 않았습니다.");
    }

    private long ownerId() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return accounts.find(authentication == null ? null : authentication.getName()).getId();
    }

    /** 카드 방향을 "<", ">", "v" 가운데 하나로. 바로 본 위치(∧)나 알 수 없는 값은 null */
    static String normalizeRotation(String rot) {
        if (rot == null) {
            return null;
        }
        return switch (rot.trim()) {
            case "<", ">" -> rot.trim();
            case "v", "V", "∨" -> "v";
            default -> null;
        };
    }
}

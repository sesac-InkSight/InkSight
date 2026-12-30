package com.inksight.exam;

import com.inksight.admin.CurrentUser;
import com.inksight.common.ApiException;
import org.springframework.http.HttpStatus;
import com.inksight.exam.ExamDtos.CreateExamRequest;
import com.inksight.exam.ExamDtos.ExamListItem;
import com.inksight.exam.ExamDtos.PageResult;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class ExamService {
    public static final List<String> CARDS = List.of("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X");

    /** 반응과 질문 단계의 글자 수 한도. 화면(record/page.js)과 같아야 한다. 평가 문항 300개에서 가장 긴 것은 122자, 281자였다 */
    private static final int MAX_RESPONSE = 200;
    private static final int MAX_INQUIRY = 1000;

    /** 새 검사의 내담자 코드가 같은 계정에 이미 있을 때의 오류 코드 */
    public static final String DUPLICATE_CLIENT_CODE = "DUPLICATE_CLIENT_CODE";

    /** 읽은 보고서가 DB 행이 아니라 파일의 예전 보고서였다는 표시 */
    private static final Long REPORT_IN_FILE = -1L;

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ExamService.class);

    private final ExamFileRepository repository;
    private final ExamStorage storage;
    private final ExamCodingRepository codings;
    private final ExamReportStorage reports;
    private final CurrentUser currentUser;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public ExamService(ExamFileRepository repository, ExamStorage storage, ExamCodingRepository codings,
                       CurrentUser currentUser,
                       ExamReportStorage reports) {
        this.repository = repository;
        this.storage = storage;
        this.codings = codings;
        this.reports = reports;
        this.currentUser = currentUser;
    }

    private static double clamp(double v) {
        return Math.clamp(v, 0, 1);
    }

    @Transactional
    public ExamDocument create(CreateExamRequest req) {
        String code = req.clientCode().trim();
        // shortcut: 동시에 두 번 눌러 둘 다 통과하는 경우는 막지 못한다(DB 유일 제약은 기존 중복 데이터 정리 뒤에 추가)
        if (repository.existsByUserIdAndClientCodeIgnoreCase(currentUser.id(), code)) {
            throw new ApiException(HttpStatus.CONFLICT, DUPLICATE_CLIENT_CODE, "이미 존재하는 내담자 코드입니다.");
        }
        ExamFile file = new ExamFile();
        file.setUserId(currentUser.id());
        file.setClientCode(code);
        file.setClientName(req.clientName() == null || req.clientName().isBlank() ? null : req.clientName().trim());
        file.setExamDate(parseDate(req.examDate()));
        repository.save(file);
        file.setFileName(ExamStorage.fileNameOf(file.getClientName(), file.getClientCode(), file.getId()));

        ExamDocument doc = new ExamDocument();
        doc.setId(file.getId());
        doc.setClientCode(file.getClientCode());
        doc.setClientName(file.getClientName());
        doc.setExamDate(req.examDate());
        doc.setState(ExamState.WRITING);
        storage.write(file.getFileName(), doc);
        return doc;
    }

    /**
     * 목록: DB 메타데이터 중 로컬에 파일이 있는 것만 보여준다(정책정의서 1장). 검사일 내림차순, 같은 날은 파일 ID 역순.
     */
    @Transactional(readOnly = true)
    public PageResult<ExamListItem> list(String q, ExamState state, int page, int size) {
        String query = q == null || q.isBlank() ? null : q.trim();
        // 파일이 없는 행(고아 행)은 목록에서 빼므로, 쪽 수도 그것을 뺀 뒤 센다. DB의 쪽 수를 쓰면 보이는 검사가 2건뿐인데 "1/2쪽"이 나온다.
        // shortcut: 조건에 맞는 행을 모두 읽어 파일 유무를 확인한 뒤 메모리에서 자른다. 검사가 수천 건이 되면 고아 행을 정리하는 쪽으로 바꾼다.
        List<ExamFile> existing = repository.search(currentUser.id(), query, state,
                        Pageable.unpaged(Sort.by(Sort.Order.desc("examDate"), Sort.Order.desc("id"))))
                .getContent().stream().filter(f -> storage.exists(f.getFileName())).toList();
        int pageSize = Math.clamp(size, 1, 50);
        int pageNo = Math.max(page, 0);
        int from = (int) Math.min((long) pageNo * pageSize, existing.size());
        List<ExamListItem> items = new ArrayList<>();
        for (ExamFile f : existing.subList(from, Math.min(from + pageSize, existing.size()))) {
            int count = (int) codings.countByExamId(f.getId());
            items.add(new ExamListItem(f.getId(), f.getClientCode(), f.getClientName(), f.getExamDate().toString(),
                    f.getState(), f.getState().getLabel(), count,
                    f.getUpdatedAt() == null ? null : f.getUpdatedAt().withNano(0).toString()));
        }
        return new PageResult<>(items, pageNo, pageSize, existing.size(), (existing.size() + pageSize - 1) / pageSize);
    }

    /**
     * 검색창 추천어: 저장된 내담자 코드와 이름 중 입력한 글자가 든 것. 글자로 시작하는 것을 앞에 둔다.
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
        repository.suggestCodes(currentUser.id(), key, page).forEach(t -> all.add(new ExamDtos.Suggestion(t, "code")));
        repository.suggestNames(currentUser.id(), key, page).forEach(t -> all.add(new ExamDtos.Suggestion(t, "name")));
        String lower = key.toLowerCase();
        // 글자로 시작하는 것이 먼저, 그다음 가나다·알파벳 순(정렬은 안정적이라 코드가 이름보다 앞에 온다)
        all.sort((a, c) -> Boolean.compare(!a.text().toLowerCase().startsWith(lower), !c.text().toLowerCase().startsWith(lower)));
        return all.stream().limit(max).toList();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ExamDocument getForReportUpdate(long id) {
        locked(id);
        return get(id);
    }

    @Transactional(readOnly = true)
    public ExamDocument get(long id) {
        ExamFile f = file(id);
        if (!storage.exists(f.getFileName())) {
            throw ApiException.notFound("검사 파일을 찾을 수 없습니다. 로컬 데이터 폴더를 확인해 주세요.");
        }
        ExamDocument doc = storage.read(f.getFileName());
        doc.setState(f.getState()); // 상태는 DB가 기준이다(JSON 파일은 늦게 갱신될 수 있다)
        // 코드·이름·검사일도 DB가 기준이다. 고치기 전에 읽어 간 분석이 파일에 옛 값을 다시 쓸 수 있다
        doc.setClientCode(f.getClientCode());
        doc.setClientName(f.getClientName());
        doc.setExamDate(f.getExamDate().toString());
        doc.setRecordVersion(f.getRecordVersion());
        // 반응과 부호는 DB(EXAM_CODING)가 기준이다.
        doc.setResponses(new ArrayList<>(
                codings.findByExamIdOrderByCardNoAscResponseNoAsc(id).stream().map(this::toResponse).toList()));
        // 보고서는 DB(EXAM_REPORT)가 기준이다. DB에 없는데 파일에 있으면 아직 옮기지 못한 예전 보고서다(#97)
        Long reportId = reports.idOf(id);
        doc.setLoadedReportId(reportId != null ? reportId : doc.getReport() != null ? REPORT_IN_FILE : null);
        doc.setReport(reports.find(id).orElse(doc.getReport()));
        doc.setReportInDb(null);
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
        r.setCoding(toCoding(c));
        return r;
    }

    /** 행에 저장된 부호. 아직 분석하지 않은 반응이면 null */
    private ExamDocument.Coding toCoding(ExamCoding row) {
        if (row.getConfirmed() == null) {
            return null;
        }
        ExamDocument.Coding c = new ExamDocument.Coding();
        c.setCode(row.getCode());
        c.setAiCode(row.getAiCode());
        c.readConfidence(row.getConfidence());
        c.setEvidence(row.getEvidence());
        c.setConfirmed(row.getConfirmed());
        c.setStatus(row.getStatus());
        c.setRuleIssues(fromJson(row.getRuleIssueList(), new TypeReference<>() {}));
        c.setUncertainFields(fromJson(row.getUncertainFields(), new TypeReference<>() {}));
        c.setAlternatives(fromJson(row.getAlternatives(), new TypeReference<>() {}));
        c.setLocation(row.getLocation());
        c.setAreaCodes(fromJson(row.getAreaCodes(), new TypeReference<>() {}));
        c.setSpaceCandidate(Boolean.TRUE.equals(row.getSpaceCandidate()));
        c.setLocationUncertain(Boolean.TRUE.equals(row.getLocationUncertain()));
        c.setAiModel(row.getAiModel());
        c.setPromptVersion(row.getPromptVersion());
        c.setResponseMasked(row.getResponseMasked());
        c.setReasonMasked(row.getReasonMasked());
        return c;
    }

    /** 부호를 행에 옮긴다. null이면 부호 칸을 모두 비운다(검사 기록으로 돌아갈 때) */
    private void putCoding(ExamCoding row, ExamDocument.Coding coding) {
        ExamDocument.Coding c = coding == null ? new ExamDocument.Coding() : coding;
        row.setConfirmed(coding == null ? null : c.isConfirmed());
        row.setCode(c.getCode());
        row.setAiCode(c.getAiCode());
        row.setConfidence(c.getConfidence());
        row.setEvidence(c.getEvidence());
        row.setStatus(c.getStatus());
        row.setRuleIssueList(coding == null ? null : toJson(c.getRuleIssues()));
        row.setUncertainFields(coding == null ? null : toJson(c.getUncertainFields()));
        row.setAlternatives(coding == null ? null : toJson(c.getAlternatives()));
        row.setLocation(c.getLocation());
        row.setAreaCodes(coding == null ? null : toJson(c.getAreaCodes()));
        row.setSpaceCandidate(coding == null ? null : c.isSpaceCandidate());
        row.setLocationUncertain(coding == null ? null : c.isLocationUncertain());
        row.setAiModel(c.getAiModel());
        row.setPromptVersion(c.getPromptVersion());
        row.setResponseMasked(c.getResponseMasked());
        row.setReasonMasked(c.getReasonMasked());
    }

    private String toJson(Object v) {
        return v == null ? null : mapper.writeValueAsString(v);
    }

    private <T> List<T> fromJson(String json, TypeReference<List<T>> type) {
        return json == null ? null : mapper.readValue(json, type);
    }

    private ExamCoding toEntity(ExamFile exam, ExamDocument.Response r) {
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
        int bumped = baseVersion == null ? repository.bumpRecordVersion(id) : repository.bumpRecordVersionIf(id, baseVersion);
        if (bumped == 0 && baseVersion != null && repository.existsById(id)) {
            throw new ApiException(HttpStatus.CONFLICT, "RECORD_CONFLICT",
                    "다른 탭이나 화면에서 이 검사 기록이 먼저 바뀌었습니다. 지금 화면의 내용은 저장하지 않았습니다.");
        }
        ExamDocument doc = get(id);
        if (doc.getState().atLeast(ExamState.ENCODING)) {
            throw ApiException.conflict("결과지 분석을 시작한 검사는 기록을 고칠 수 없습니다.");
        }
        Set<String> ids = new HashSet<>();
        for (ExamDocument.Response r : responses) {
            if (!CARDS.contains(r.getCard())) {
                throw ApiException.badRequest("카드 번호가 올바르지 않습니다.");
            }
            if (tooLong(r.getResponse(), MAX_RESPONSE)) {
                throw ApiException.badRequest("카드 " + r.getCard() + "에 200자를 넘는 반응이 있습니다. 줄여 주세요.");
            }
            if (tooLong(r.getInquiry(), MAX_INQUIRY)) {
                throw ApiException.badRequest("카드 " + r.getCard() + "에 1,000자를 넘는 질문 단계가 있습니다. 줄여 주세요.");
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
        // 반응 전체를 DB에 통째로 덮어쓴다. 예전 부호도 함께 지워진다.
        ExamFile f = file(id);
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
        saveResponses(id, all);
        return added;
    }

    private static boolean tooLong(String text, int max) {
        return text != null && text.length() > max;
    }

    /**
     * EXAM_CODING의 response·reason에서 from을 모두 to로 바꾼다(목록 순서대로). 바뀐 행 수를 돌려준다.
     */
    @Transactional
    public int replaceWords(long id, List<String[]> pairs) {
        repository.bumpRecordVersion(id); // 기록이 바뀌므로 다른 탭이 가진 번호는 낡은 것이 된다
        ExamFile f = file(id);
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
            // 원래 긴 글은 더 길어질 때만 거절한다. 그렇지 않으면 긴 글 하나가 전체 대체를 막는다
            if (tooLong(response, MAX_RESPONSE) && response.length() > c.getResponse().length()) {
                throw ApiException.badRequest("바꾼 반응이 200자를 넘습니다.");
            }
            if (tooLong(reason, MAX_INQUIRY) && reason.length() > c.getReason().length()) {
                throw ApiException.badRequest("바꾼 질문 단계가 1,000자를 넘습니다.");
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
            ExamFile f = file(id);
            f.setState(ExamState.EXAMINATION);
            repository.save(f);
            doc.setState(ExamState.EXAMINATION);
        }
        return doc;
    }

    @Transactional
    public void complete(long id) {
        locked(id);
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
        locked(id);
        ExamDocument doc = get(id);
        if (!doc.getState().atLeast(ExamState.ENCODING)) {
            return doc;
        }
        // 돌고 있는 재분석이 끝나면서 분석 단계로 되돌리지 못하게 기록 번호를 올린다
        repository.bumpRecordVersion(id);
        doc.setRecordVersion(doc.getRecordVersion() + 1);
        doc.getResponses().forEach(r -> r.setCoding(null));
        doc.setSummary(null);
        doc.setReport(null);
        doc.setState(ExamState.EXAMINATION);
        save(doc);
        return doc;
    }

    @Transactional
    public void delete(long id) {
        ExamFile f = locked(id);
        repository.moveToTrash(id, LocalDateTime.now()); // 기록·보고서·파일은 남긴다(ExamTrashService)
    }

    /** 파일을 쓴 뒤 트랜잭션이 끝나면 할 일 */
    private static void afterTransaction(long id, Runnable committed, Runnable rolledBack) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            committed.run();
            return;
        }
        FileChanges changes = TransactionSynchronizationManager.getSynchronizations().stream()
                .filter(FileChanges.class::isInstance).map(FileChanges.class::cast).findFirst().orElse(null);
        if (changes == null) {
            changes = new FileChanges();
            TransactionSynchronizationManager.registerSynchronization(changes);
        }
        changes.all.add(new FileChange(id, committed, rolledBack));
    }

    private record FileChange(long examId, Runnable committed, Runnable rolledBack) {}

    /**
     * 한 트랜잭션에서 바꾼 파일들. 롤백되면 마지막 것부터 거꾸로 되돌려야 맨 처음 내용으로 돌아간다(#97).
     * 커밋 결과를 알 수 없을 때(STATUS_UNKNOWN)는 아무것도 하지 않는다.
     */
    private static final class FileChanges implements TransactionSynchronization {
        private final List<FileChange> all = new ArrayList<>();

        @Override
        public void afterCompletion(int status) {
            if (status == STATUS_COMMITTED) {
                all.forEach(c -> run(c, c.committed()));
            } else if (status == STATUS_ROLLED_BACK) {
                all.reversed().forEach(c -> run(c, c.rolledBack()));
            }
        }

        private static void run(FileChange change, Runnable work) {
            try {
                work.run();
            } catch (RuntimeException e) {
                log.warn("검사 {}의 기록 파일을 정리하지 못했습니다: {}", change.examId(), e.getClass().getSimpleName());
            }
        }
    }

    /**
     * 내담자 이름을 고친다. 파일명에 이름이 들어 있으므로 새 이름의 파일을 먼저 쓰고, DB 커밋이 끝난 뒤 옛 파일을 지운다.
     * 롤백되면 옛 파일이 그대로 남고 새 파일을 지운다.
     */
    @Transactional
    public void update(long id, ExamDtos.UpdateExamRequest req) {
        ExamFile f = locked(id);
        if (!storage.exists(f.getFileName())) {
            throw ApiException.notFound("검사 기록 파일을 찾을 수 없습니다.");
        }
        String name = req.clientName() == null || req.clientName().isBlank() ? null : req.clientName().trim();
        String code = req.clientCode() == null ? f.getClientCode() : req.clientCode().trim();
        // 대소문자만 바꾸는 것은 자기 자신이라 겹침으로 보지 않는다
        if (!code.equalsIgnoreCase(f.getClientCode()) && repository.existsByUserIdAndClientCodeIgnoreCase(f.getUserId(), code)) {
            throw new ApiException(HttpStatus.CONFLICT, DUPLICATE_CLIENT_CODE, "이미 존재하는 내담자 코드입니다.");
        }
        LocalDate date = req.examDate() == null ? f.getExamDate() : parseDate(req.examDate());
        String oldFile = f.getFileName();
        String newFile = ExamStorage.fileNameOf(name, code, f.getId());

        ExamDocument doc = storage.read(oldFile);
        doc.setClientCode(code);
        doc.setClientName(name);
        doc.setExamDate(date.toString());
        String before = storage.raw(oldFile);
        storage.write(newFile, doc);
        if (newFile.equals(oldFile)) {
            String after = storage.raw(newFile);
            afterTransaction(id, () -> { }, () -> storage.restore(oldFile, after, before));
        } else {
            afterTransaction(id, () -> storage.moved(oldFile, newFile), () -> storage.discard(newFile));
        }
        f.setClientCode(code);
        f.setClientName(name);
        f.setExamDate(date);
        f.setFileName(newFile);
        f.setUpdatedAt(LocalDateTime.now());
        repository.save(f);
    }

    /**
     * 부호와 상태 및 보고서는 DB에 저장한다. 요약표의 기존 저장 방식은 유지한다. 반응 글은 여기서 바꾸지 않는다(saveResponses가 한다).
     * 문서를 읽은 뒤 검사 기록이 바뀌었으면(예: AI 분석이 도는 동안 반응을 고침) 다른 반응에 부호가 붙지 않도록 409로 막는다.
     */
    @Transactional
    public void save(ExamDocument doc) {
        ExamFile f = locked(doc.getId());
        String file = f.getFileName();
        saveCodings(f, doc);
        ExamDocument old = storage.exists(file) ? storage.read(file) : null;
        ExamDocument.Report legacy = old == null ? null : old.getReport();
        saveReport(f, doc, legacy, old == null ? null : old.getReportInDb());
        f.setState(doc.getState());
        f.setUpdatedAt(LocalDateTime.now());
        repository.save(f);
        List<ExamDocument.Response> responses = doc.getResponses();
        ExamDocument.Report report = doc.getReport();
        doc.setResponses(new ArrayList<>()); // 반응과 부호는 파일에 남기지 않는다
        // 보고서는 DB에만 저장한다. 예전 원본(#97)은 다음에 켜서 DB를 확인할 때까지 그대로 두고, 보고서를 지울 때는
        // 커밋 전에 함께 지운다. 그래야 지운 보고서가 원본에서 되살아나지 않는다
        boolean keep = report != null && legacy != null;
        doc.setReport(keep ? legacy : null);
        doc.setReportInDb(keep ? ExamReportStorage.hash(legacy) : null);
        try {
            String before = old == null ? null : storage.raw(file);
            storage.write(file, doc);
            if (before != null) {
                String after = storage.raw(file);
                Runnable committed = () -> { };
                if (keep) {
                    // 커밋된 뒤에는 남겨 둔 원본도 방금 저장한 보고서로 바꾼다. DB가 커밋을 잃어도 옛 보고서로 돌아가지 않는다
                    doc.setReport(report);
                    doc.setReportInDb(ExamReportStorage.hash(report));
                    String latest = storage.seal(doc);
                    committed = () -> storage.restore(file, after, latest);
                }
                afterTransaction(f.getId(), committed, () -> storage.restore(file, after, before));
            }
        } finally {
            doc.setResponses(responses);
            doc.setReport(report);
            doc.setReportInDb(null);
        }
        doc.setLoadedReportId(reports.idOf(f.getId()));
    }

    /** 보고서를 DB에 저장한다. 읽은 뒤 지워진 보고서를 되살리거나, 아직 옮기지 못한 예전 보고서를 잃는 저장은 막는다 */
    private void saveReport(ExamFile f, ExamDocument doc, ExamDocument.Report legacy, String mark) {
        ExamDocument.Report report = doc.getReport();
        Long current = reports.idOf(f.getId());
        Long loaded = doc.getLoadedReportId();
        boolean deletedMeanwhile = REPORT_IN_FILE.equals(loaded)
                ? current != null || legacy == null // 그사이 다른 요청이 DB에 저장했거나 지웠다
                : loaded != null && !loaded.equals(current);
        if (report != null && deletedMeanwhile) {
            throw ApiException.conflict("그사이 보고서가 바뀌거나 지워져 저장하지 않았습니다. 새로 고친 뒤 다시 시도해 주세요.");
        }
        String hash = legacy == null ? null : ExamReportStorage.hash(legacy);
        if (hash == null || hash.equals(mark)) {
            reports.save(f, report);
            return;
        }
        // 파일에 아직 옮기지 못한 예전 보고서가 있다
        boolean safe = current == null
                ? report != null
                : hash.equals(reports.find(f.getId()).map(ExamReportStorage::hash).orElse(null));
        if (!safe) {
            throw legacyNotMoved();
        }
        try {
            reports.save(f, report);
        } catch (DataIntegrityViolationException e) {
            throw legacyNotMoved();
        }
    }

    private static ApiException legacyNotMoved() {
        return ApiException.conflict("예전 보고서를 아직 새 저장소로 옮기지 못해 이 검사를 바꿀 수 없습니다. 관리자에게 문의해 주세요.");
    }

    private void saveCodings(ExamFile f, ExamDocument doc) {
        Map<String, ExamCoding> rows = new HashMap<>();
        codings.findByExamIdOrderByCardNoAscResponseNoAsc(f.getId()).forEach(c -> rows.put(String.valueOf(c.getId()), c));
        if (doc.getRecordVersion() != f.getRecordVersion()
                || !doc.getResponses().stream().allMatch(r -> rows.containsKey(r.getId()))) {
            throw ApiException.conflict("그사이 검사 기록이 바뀌어 저장하지 않았습니다. 새로 고친 뒤 다시 시도해 주세요.");
        }
        doc.getResponses().forEach(r -> putCoding(rows.get(r.getId()), r.getCoding()));
    }

    /**
     * 기록을 읽어 가서 오래 걸리는 일(결과지 분석)을 끝낸 뒤, 그사이 기록이 바뀌지 않았을 때만 기록 번호를 올린다.
     * 바뀌었다면 false: 읽어 간 옛 반응으로 덮어쓰면 그사이 고친 기록이 사라지므로 결과를 버려야 한다.
     * 번호 확인과 올리기가 한 번의 UPDATE라 확인한 뒤에 들어온 자동 저장은 옛 번호로 와서 막힌다.
     */
    @Transactional
    public boolean claimRecordVersion(long id, long base) {
        return repository.bumpRecordVersionIf(id, base) == 1;
    }

    /**
     * 로그인한 계정의 검사인지 확인한다. 없으면 404, 남의 검사면 403.
     * 검사 번호를 본문이나 작업 번호로 받는 요청은 ExamInterceptor가 볼 수 없어서 서비스에서 직접 확인한다.
     */
    public ExamFile requireOwned(long id) {
        ExamFile f = file(id);
        Long me = currentUser.id();
        if (me == null || !me.equals(f.getUserId())) {
            throw ApiException.forbidden("해당 검사에 접근할 권한이 없습니다.");
        }
        return f;
    }

    /** 트랜잭션이 끝날 때까지 이 검사의 다른 저장·삭제를 기다리게 하고 읽는다 */
    private ExamFile locked(long id) {
        return repository.findForUpdate(id).orElseThrow(() -> ApiException.notFound("검사를 찾을 수 없습니다."));
    }

    private ExamFile file(long id) {
        return repository.findById(id).orElseThrow(() -> ApiException.notFound("검사를 찾을 수 없습니다."));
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

    /** 모양(yyyy-MM-dd)은 요청 검사를 통과해도 2026-13-45처럼 없는 날짜일 수 있다 */
    private static LocalDate parseDate(String date) {
        try {
            return LocalDate.parse(date);
        } catch (java.time.format.DateTimeParseException e) {
            throw ApiException.badRequest("검사일이 올바른 날짜가 아닙니다.");
        }
    }
}

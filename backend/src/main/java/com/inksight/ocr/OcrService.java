package com.inksight.ocr;

import com.inksight.common.ApiException;
import com.inksight.common.AppProperties;
import com.inksight.common.CryptoConverter;
import com.inksight.exam.ExamFile;
import com.inksight.exam.ExamFileRepository;
import com.inksight.exam.ExamService;
import com.inksight.usage.AiUsage;
import com.inksight.usage.AiUsageService;
import com.inksight.usage.UsageMeter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 검사지 사진 읽기. 올리면 바로 작업(PENDING)을 만들어 돌려주고, AI 호출은 뒤에서 한다.
 * 결과는 초안이다. 사람이 확인하기 전에는 검사 기록(exam_coding)에 넣지 않는다.
 */
@Service
public class OcrService {
    /**
     * AI에 보내는 사진의 긴 변 상한(px)
     */
    static final int MAX_SIDE = 2576;
    /** 올릴 수 있는 사진의 최대 화소 수(가로×세로). 휴대폰 사진(약 1,200만~2,000만 화소)보다 넉넉하다 */
    static final long MAX_PIXELS = 100_000_000L;
    private static final Logger log = LoggerFactory.getLogger(OcrService.class);
    private final OcrJobRepository jobs;
    private final ExamFileRepository exams;
    private final OcrAi ai;
    private final ExamService examService;
    private final CryptoConverter crypto;
    private final OcrQuota quota;
    private final AiUsageService usage;
    private final Path dir;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public OcrService(OcrJobRepository jobs, ExamFileRepository exams, OcrAi ai, ExamService examService, AppProperties props, CryptoConverter crypto, OcrQuota quota, AiUsageService usage) {
        this.usage = usage;
        this.crypto = crypto;
        this.quota = quota;
        this.examService = examService;
        this.jobs = jobs;
        this.exams = exams;
        this.ai = ai;
        this.dir = Path.of(props.storagePath(), "ocr").toAbsolutePath().normalize();
    }

    /**
     * 사용이 끝났거나(기록에 추가, 읽기 실패) 더 쓸 일이 없는 작업의 사진 파일을 지운다. 지우지 못해도 작업은 계속된다.
     * 트랜잭션 안에서 부르면 DB 커밋이 끝난 뒤에 지운다. 커밋이 실패(롤백)했는데 파일만 없어지는 일을 막기 위해서다.
     */
    private void deleteImage(OcrJob job) {
        Path path = Path.of(job.getImagePath());
        long jobId = job.getId();
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteFile(path, jobId);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteFile(path, jobId);
            }
        });
    }

    private void deleteFile(Path path, long jobId) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("OCR 사진 파일을 지우지 못했습니다: job {}", jobId);
        }
    }

    /** 기록에 추가하지 않고 떠난 사진처럼 오래 남은 파일을 지운다. 파일 수정 시각 기준이라 DB를 훑지 않는다. 지운 수를 돌려준다. */
    int deleteStaleImages(Duration olderThan) {
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        Instant limit = Instant.now().minus(olderThan);
        int deleted = 0;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                try {
                    if (Files.getLastModifiedTime(f).toInstant().isBefore(limit) && Files.deleteIfExists(f)) {
                        deleted++;
                    }
                } catch (IOException e) {
                    log.warn("오래된 OCR 사진을 지우지 못했습니다");
                }
            }
        } catch (IOException e) {
            log.warn("OCR 사진 폴더를 읽지 못했습니다");
        }
        return deleted;
    }

    /** 이 서버가 시작된 시각. 이보다 전에 시작된 "읽는 중" 작업은 이전 서버가 하다 멈춘 것이다. */
    private final LocalDateTime startedAt = LocalDateTime.now();
    private static final List<OcrStatus> RUNNING_STATES = List.of(OcrStatus.PENDING, OcrStatus.RUNNING);
    /** 읽는 중으로 이 시간이 넘으면 멈춘 것으로 본다(AI 서버 시간 제한 200초보다 충분히 길다) */
    static final Duration STUCK_AFTER = Duration.ofMinutes(10);

    /**
     * 서버를 껐다 켜면 뒤에서 읽던 작업은 사라지는데 DB에는 PENDING·RUNNING이 남아 화면이 영원히 "읽는 중"에 머문다.
     * 시작할 때 이전 서버가 남긴 작업을 모두 실패로 바꿔 사용자가 "다시 읽기"를 할 수 있게 한다.
     */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationStartedEvent.class)
    @Transactional
    public int failOrphanedJobs() {
        int n = jobs.failStuck(RUNNING_STATES, OcrStatus.FAILED, "서버가 다시 시작되어 읽기가 중단되었습니다. 다시 읽어 주세요.",
                LocalDateTime.now(), startedAt);
        if (n > 0) {
            log.warn("서버 시작 전에 멈춘 OCR 작업 {}건을 실패로 바꿨습니다", n);
        }
        return n;
    }

    /** 실행 중에도 AI 호출이 끝나지 않고 멈춘 작업(스레드가 죽은 경우 등)을 실패로 바꾼다. */
    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    @Transactional
    public int failStuckJobs() {
        LocalDateTime now = LocalDateTime.now();
        int n = jobs.failStuck(RUNNING_STATES, OcrStatus.FAILED, "읽기가 너무 오래 걸려 중단했습니다. 다시 읽어 주세요.",
                now, now.minus(STUCK_AFTER));
        if (n > 0) {
            log.warn("{} 넘게 멈춘 OCR 작업 {}건을 실패로 바꿨습니다", STUCK_AFTER, n);
        }
        return n;
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 3_600_000)
    void cleanUp() {
        int n = deleteStaleImages(STALE_AFTER);
        if (n > 0) {
            log.info("오래된 OCR 사진 {}장을 지웠습니다", n);
        }
    }

    /**
     * 코드 블록 표시나 앞뒤 설명이 붙어 있어도 가장 바깥 { } 를 꺼내 JSON인지 확인한다. 아니면 null.
     */
    static String extractJson(String text) {
        if (text == null) {
            return null;
        }
        int a = text.indexOf('{'), b = text.lastIndexOf('}');
        if (a < 0 || b <= a) {
            return null;
        }
        String s = text.substring(a, b + 1);
        try {
            JsonNode n = JsonMapper.builder().build().readTree(s);
            return n.isObject() ? n.toString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 화면의 한 번에 올릴 수 있는 사진 수(10장)와 같다. 서버에서도 막아 API를 직접 불러도 넘지 못하게 한다. */
    static final int MAX_OPEN_PHOTOS = 10;
    // shortcut: 화면을 닫은 채 떠난 작업은 다음에 화면에 들어올 때 지워진다(discardOpen). 그전까지 자리를 차지하지 않도록 최근 것만 센다.
    private static final Duration OPEN_WINDOW = Duration.ofHours(2);
    /** 읽기만 하고 기록에 추가하지 않은 사진이 서버에 남는 최대 시간. 넘으면 자동으로 지운다 */
    static final Duration STALE_AFTER = Duration.ofHours(24);
    private static final List<OcrStatus> OPEN = List.of(OcrStatus.PENDING, OcrStatus.RUNNING, OcrStatus.DONE);

    /**
     * 읽기를 기다리는 사진의 상한(모든 계정 합계). 실행기가 8장씩 읽으므로, 한 장에 30초면 마지막 사람이 2~3분 기다리는 양이다.
     * shortcut: 세고 저장하는 사이에 다른 업로드가 끼면 몇 장 넘을 수 있다. 실제 읽기 시간을 재면 값을 조정한다.
     */
    static final int MAX_WAITING = 40;

    private static final List<String> DOCUMENTS = List.of("docx", "hwpx", "pdf", "txt");

    public OcrJob create(Long examId, MultipartFile file) {
        return create(examId, file, false);
    }

    /** document: 불러오기(문서 파일). 아니면 검사지 사진 */
    public OcrJob create(Long examId, MultipartFile file, boolean document) {
        ExamFile exam = ownedExam(examId);
        if (jobs.countByExam_IdAndStatusInAndCreatedAtAfter(examId, OPEN, LocalDateTime.now().minus(OPEN_WINDOW))
                >= MAX_OPEN_PHOTOS) {
            throw ApiException.conflict("한 번에 올릴 수 있는 사진은 최대 " + MAX_OPEN_PHOTOS
                    + "장입니다. 읽은 사진을 기록에 추가하거나 화면에서 삭제한 뒤 올려 주세요.");
        }
        if (jobs.countByStatus(OcrStatus.PENDING) >= MAX_WAITING) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "지금 이용자가 많아요. 잠시 뒤 다시 올려 주세요.");
        }
        if (file == null || file.isEmpty()) {
            throw ApiException.badRequest("사진 파일이 없습니다");
        }
        // 문서는 그대로 두고(글자는 AI 서버가 뽑는다) 사진만 JPEG로 바꾼다. 확장자로 나중에 무엇인지 안다
        String ext = "jpg";
        byte[] content;
        if (document) {
            String name = String.valueOf(file.getOriginalFilename()).toLowerCase(Locale.ROOT);
            ext = DOCUMENTS.stream().filter(e -> name.endsWith("." + e)).findFirst()
                    .orElseThrow(() -> ApiException.badRequest("docx, hwpx, pdf, txt 파일만 불러올 수 있습니다"));
            try {
                content = file.getBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        } else {
            content = toJpeg(file);
        }
        Path path = dir.resolve(UUID.randomUUID() + "." + ext);
        try {
            Files.createDirectories(dir);
            Files.write(path, crypto.encryptBytes(content)); // 디스크에는 암호화해서 둔다
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        OcrJob job = new OcrJob();
        job.setExam(exam);
        job.setImagePath(path.toString());
        return jobs.save(job);
    }

    /**
     * jpeg/png만 받는다(파일 앞부분으로 확인). 긴 변이 MAX_SIDE를 넘으면 줄이고, 투명 배경은 흰색으로 채워 JPEG로 만든다.
     */
    public static byte[] toJpeg(MultipartFile file) {
        try {
            byte[] raw = file.getBytes();
            boolean jpg = raw.length > 3 && (raw[0] & 0xFF) == 0xFF && (raw[1] & 0xFF) == 0xD8;
            boolean png = raw.length > 8 && (raw[0] & 0xFF) == 0x89 && raw[1] == 'P' && raw[2] == 'N' && raw[3] == 'G';
            if (!jpg && !png) {
                throw ApiException.badRequest("JPEG 또는 PNG 사진만 올릴 수 있습니다");
            }
            BufferedImage src = decodeBounded(raw);
            int w = src.getWidth(), h = src.getHeight();
            double scale = Math.min(1.0, (double) MAX_SIDE / Math.max(w, h));
            int nw = Math.max(1, (int) Math.round(w * scale)), nh = Math.max(1, (int) Math.round(h * scale));
            BufferedImage out = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = out.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, nw, nh);
            g.drawImage(src, 0, 0, nw, nh, null);
            g.dispose();
            // 휴대폰이 누인 채 저장한 사진을 EXIF 방향대로 세운다(다시 저장하면 그 표시가 사라지므로 미리 돌려 둔다)
            out = ExifOrientation.apply(out, jpg ? ExifOrientation.of(raw) : 1);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(out, "jpg", bos);
            return bos.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 사진을 메모리에 올리기 전에 헤더에서 가로·세로만 먼저 확인한다. 파일은 10MB 이하여도 압축률이 높은 사진(예: 한 색으로 채운 수만 픽셀 PNG)은
     * 풀면 수 GB가 되어 서버 메모리를 바닥낼 수 있다(압축 폭탄).
     * - 화소 수가 MAX_PIXELS를 넘으면 거절한다.
     * - 그보다 작아도 긴 변이 MAX_SIDE의 2배를 넘으면 줄여서 읽는다(부분 추출). 전체 크기로 풀지 않으므로 메모리가 일정하다.
     */
    static BufferedImage decodeBounded(byte[] raw) throws IOException {
        try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(raw))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw ApiException.badRequest("사진을 읽을 수 없습니다");
            }
            var reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w <= 0 || h <= 0) {
                    throw ApiException.badRequest("사진을 읽을 수 없습니다");
                }
                if ((long) w * h > MAX_PIXELS) {
                    throw ApiException.badRequest("사진이 너무 큽니다(" + w + "×" + h + "). 가로·세로 합쳐 "
                            + MAX_PIXELS / 1_000_000 + "백만 화소 이하로 줄여 올려 주세요.");
                }
                var param = reader.getDefaultReadParam();
                int step = Math.max(1, Math.max(w, h) / MAX_SIDE);
                if (step > 1) {
                    param.setSourceSubsampling(step, step, 0, 0);
                }
                BufferedImage img = reader.read(0, param);
                if (img == null) {
                    throw ApiException.badRequest("사진을 읽을 수 없습니다");
                }
                return img;
            } catch (javax.imageio.IIOException e) {
                // 깨진 파일, 지원하지 않는 색 형식(CMYK 등)
                throw ApiException.badRequest("사진을 읽을 수 없습니다. 다른 사진으로 올려 주세요.");
            } finally {
                reader.dispose();
            }
        }
    }

    /**
     * 검사자가 확인·수정한 반응을 검사 기록에 넣는다. 이때만 기록(exam_coding)에 저장되며, 같은 사진은 한 번만 확정할 수 있다.
     * 여러 장의 사진을 한 번에 확정한다(전부 같은 검사의 읽기가 끝난 사진이어야 하고, 하나라도 어긋나면 아무것도 넣지 않는다).
     */
    @Transactional
    public int confirm(List<Long> jobIds, java.util.Map<Integer, List<String[]>> byCard) {
        List<OcrJob> list = new java.util.ArrayList<>();
        for (Long jobId : new java.util.LinkedHashSet<>(jobIds)) {
            OcrJob job = get(jobId);
            if (job.getStatus() == OcrStatus.CONFIRMED) {
                throw ApiException.conflict("이미 기록에 추가한 사진이 있습니다.");
            }
            if (job.getStatus() != OcrStatus.DONE) {
                throw ApiException.conflict("읽기가 끝난 사진만 기록에 추가할 수 있습니다.");
            }
            if (!list.isEmpty() && !list.getFirst().getExam().getId().equals(job.getExam().getId())) {
                throw ApiException.badRequest("서로 다른 검사의 사진은 함께 추가할 수 없습니다.");
            }
            list.add(job);
        }
        Long examId = list.getFirst().getExam().getId();
        for (OcrJob job : list) {
            // 위의 상태 확인은 동시에 온 요청을 막지 못한다. 먼저 차지한 요청만 기록에 넣게 한다(졌으면 롤백)
            if (jobs.claim(job.getId(), OcrStatus.DONE, OcrStatus.CONFIRMED, LocalDateTime.now()) == 0) {
                throw ApiException.conflict("이미 기록에 추가한 사진이 있습니다.");
            }
        }
        int added = examService.appendResponses(examId, byCard);
        for (OcrJob job : list) {
            deleteImage(job); // 읽은 결과는 기록에 들어갔으니 사진은 더 쓰지 않는다
        }
        return added;
    }

    /** 사용자가 화면에서 지운 사진. 기록에 이미 추가한 작업은 기록의 근거로 남기므로 지우지 않는다. */
    @Transactional
    public void discard(Long id) {
        OcrJob job = get(id);
        if (job.getStatus() == OcrStatus.CONFIRMED) {
            throw ApiException.conflict("이미 기록에 추가한 사진은 지울 수 없습니다.");
        }
        deleteImage(job);
        jobs.deleteAllByIdInBatch(List.of(id)); // 이미 다른 요청이 지웠어도(행 0개) 실패하지 않는다
    }

    /**
     * 화면을 새로 열면 이전에 올린 사진 목록을 되살리지 못한다. 그래서 들어올 때 기록에 추가하지 않은 작업을 모두 지워
     * 사용자가 볼 수 없는 작업이 10장 제한을 차지하지 않게 한다. 지운 수를 돌려준다.
     */
    @Transactional
    public int discardOpen(Long examId) {
        ownedExam(examId);
        List<OcrJob> open = jobs.findByExam_IdAndStatusNot(examId, OcrStatus.CONFIRMED);
        open.forEach(this::deleteImage);
        // 화면이 열릴 때 이 정리를 두 번 부르거나 개별 삭제와 겹치면 같은 행을 두 번 지우려 해 낙관적 잠금 오류(500)가 났다.
        // 일괄 삭제는 이미 없는 행도 오류로 보지 않는다
        jobs.deleteAllByIdInBatch(open.stream().map(OcrJob::getId).toList());
        return open.size();
    }

    /** 로그인한 계정의 검사만 돌려준다. 없으면 404, 남의 검사면 403 */
    private ExamFile ownedExam(Long examId) {
        return examService.requireOwned(examId);
    }

    /** 내 검사의 작업만 돌려준다. 작업 번호만 알면 남의 결과와 사진을 볼 수 있던 구멍을 막는다. */
    public OcrJob get(Long id) {
        OcrJob job = jobs.findById(id).orElseThrow(() -> ApiException.notFound("작업을 찾을 수 없습니다"));
        ownedExam(job.getExam().getId());
        return job;
    }

    public byte[] image(OcrJob job) {
        try {
            return crypto.decryptBytes(Files.readAllBytes(Path.of(job.getImagePath())));
        } catch (IOException e) {
            throw ApiException.notFound("사진 파일을 찾을 수 없습니다");
        }
    }

    /**
     * 뒤에서 AI를 부른다. 실패는 작업 상태(FAILED)에 남기고 예외를 밖으로 던지지 않는다.
     */
    @Async
    public void run(Long id, Runnable refund) { // refund: 쓴 횟수를 돌려주는 동작. 관리자처럼 세지 않았으면 null
        // 차례를 기다리는 동안 시간 초과로 실패 처리됐으면 AI를 부르지 않는다. 확인과 변경을 한 번에 해야 그 사이에 바뀌지 않는다
        boolean claimed = jobs.claim(id, OcrStatus.PENDING, OcrStatus.RUNNING, LocalDateTime.now()) == 1;
        OcrJob job = jobs.findById(id).orElse(null);
        if (job == null) {
            return;
        }
        if (!claimed) {
            if (refund != null) {
                refund.run();
            }
            deleteImage(job);
            return;
        }
        String ext = job.getImagePath().substring(job.getImagePath().lastIndexOf('.') + 1);
        boolean document = DOCUMENTS.contains(ext);
        UsageMeter meter = UsageMeter.single();
        String errorCode = null;
        try {
            byte[] content = crypto.decryptBytes(Files.readAllBytes(Path.of(job.getImagePath())));
            OcrAi.Result r = document ? ai.readDocument(content, ext) : ai.read(content);
            quota.clearExhausted();
            job.setModel(r.model());
            job.setInputTokens(r.inputTokens());
            job.setOutputTokens(r.outputTokens());
            log.info("OCR job {} 모델={} 입력토큰={} 출력토큰={}", id, r.model(), r.inputTokens(), r.outputTokens());
            meter.answered(r.model(), null, r.usage());
            String json = extractJson(r.rawText());
            if (json == null) {
                errorCode = "AI_FAILED";
                job.setStatus(OcrStatus.FAILED);
                job.setError("AI 응답이 JSON 형식이 아닙니다");
            } else {
                job.setRawResult(json);
                job.setStatus(OcrStatus.DONE);
            }
        } catch (ApiException e) {
            // 사용자에게 안내할 수 있는 이유(거절, 분량 초과 등)는 그대로 보여 준다
            log.warn("OCR job {} 실패: {}", id, e.getMessage());
            errorCode = AiUsageService.failure(e.getCode());
            boolean exhausted = OcrQuota.PROVIDER_EXHAUSTED.equals(e.getCode());
            if (exhausted) {
                quota.markExhausted(); // 이후 업로드는 쿨다운 동안 AI를 부르지 않고 바로 거절한다
            }
            // 사용 한도가 바닥난 것은 읽지 못했고 사용자 잘못도 아니니 함께 돌려준다
            if (refund != null && (exhausted || OcrQuota.AI_NOT_CALLED.equals(e.getCode()))) {
                refund.run();
            }
            job.setStatus(OcrStatus.FAILED);
            job.setError(e.getMessage());
        } catch (Exception e) {
            errorCode = "ERROR";
            // 사진이나 응답 내용이 메시지에 섞일 수 있어 종류만 남긴다
            log.warn("OCR job {} 실패: {}", id, e.getClass().getSimpleName());
            job.setStatus(OcrStatus.FAILED);
            job.setError("사진을 읽는 중 오류가 발생했습니다 (" + e.getClass().getSimpleName() + ")");
        }
        usage.record(AiUsage.OCR, job.getExam().getId(), meter, errorCode);
        if (!jobs.existsById(id)) { // 읽는 동안 사용자가 사진을 지웠다. 다시 만들지 않는다
            deleteImage(job);
            return;
        }
        job.setUpdatedAt(LocalDateTime.now());
        jobs.save(job);
        // 다시 읽기는 새로 올리므로 실패한 작업의 파일은 필요 없다. 문서는 화면에 다시 보여 주지 않으므로 읽고 나면 바로 지운다
        if (job.getStatus() == OcrStatus.FAILED || document) {
            deleteImage(job);
        }
    }
}

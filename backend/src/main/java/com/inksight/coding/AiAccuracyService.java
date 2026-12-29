package com.inksight.coding;

import com.inksight.exam.ExamDtos.PageResult;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 관리자 AI 정확도 대시보드(부호 추천 Agent 5-1). ai_feedback에서 반응마다 마지막 줄만 센다.
 * 수락률은 진짜 정확도가 아니다(사람은 틀린 답도 수락한다). 정답 세트 점수와 함께 본다.
 */
@Service
public class AiAccuracyService {
    static final String[] FIELDS = {"location", "space", "dq", "determinants", "fq", "pair", "contents", "popular",
            "z", "specials"};
    static final Map<String, String> FIELD_NAMES = Map.of("location", "반응영역", "space", "S", "dq", "발달질",
            "determinants", "결정인", "fq", "형태질", "pair", "쌍반응", "contents", "반응내용", "popular", "평범반응",
            "z", "Z", "specials", "특수점수");
    private static final double[][] CONF_BUCKETS = {{0, .5}, {.5, .7}, {.7, .85}, {.85, 1.01}};
    private static final List<String> ROMAN = List.of("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X");

    private final AiFeedbackRepository repo;

    public AiAccuracyService(AiFeedbackRepository repo) {
        this.repo = repo;
    }

    public record Rate(String label, long total, long count, Double rate) {
        static Rate of(String label, long total, long count) {
            return new Rate(label, total, count, total == 0 ? null : Math.round(count * 1000.0 / total) / 1000.0);
        }
    }

    public record Direction(String field, String ai, String fin, long count, long users) {}

    /** 추세 그래프 한 점: 그 날(또는 그 주)에 확정한 반응 수와 칸 정확도 */
    public record Point(String date, long responses, long cells, long kept, Double rate) {}

    /**
     * cellAccuracy: 칸 정확도 = 고치지 않은 칸 / (AI 제안이 있던 반응 × 10칸).
     * trendUnit: "day" 또는 "week"(기간이 60일을 넘으면 주 단위, 주는 월요일 날짜로 표시).
     */
    public record Stats(String from, String to, long total, Rate accepted, Rate noSuggestion, Rate ruleIssues,
                        Rate cellAccuracy, String trendUnit, List<Point> trend, List<Rate> versionCells,
                        List<Rate> fieldAccuracy,
                        List<Rate> cards, List<Rate> confidence, List<Rate> versions,
                        List<Rate> users, List<Direction> directions) {}

    /** 항목 하나가 어떻게 바뀌었는지. field는 화면에 보이는 이름 */
    public record Diff(String field, String ai, String fin) {}

    /** 고쳐서 확정한 반응 하나. diffs가 비면 10칸 값은 같고 표기만 바뀐 것 */
    public record Change(Long id, String createdAt, Long examId, String card, int responseNo, Long userId,
                         String aiCode, String code, List<Diff> diffs) {}

    private static final int TREND_DAY_LIMIT = 60;

    /** 기간 안의 기록에서 반응마다 마지막 줄(가린 원문 포함). 내려받기용 */
    @Transactional(readOnly = true)
    public List<AiFeedback> latest(LocalDate from, LocalDate to, String model, String promptVersion) {
        return filter(repo.latest(start(from), end(to)), model, promptVersion);
    }

    private static LocalDateTime start(LocalDate from) {
        return (from == null ? LocalDate.of(2000, 1, 1) : from).atStartOfDay();
    }

    private static LocalDateTime end(LocalDate to) {
        return (to == null ? LocalDate.now() : to).plusDays(1).atStartOfDay();
    }

    /** 마지막 줄을 먼저 고른 뒤에 거른다. 먼저 거르면 다시 확정한 반응의 옛 줄이 마지막 줄처럼 남는다 */
    private static List<AiFeedback> filter(List<AiFeedback> rows, String model, String promptVersion) {
        return rows.stream()
                .filter(f -> model == null || model.isBlank() || model.equals(f.getAiModel()))
                .filter(f -> promptVersion == null || promptVersion.isBlank() || promptVersion.equals(f.getPromptVersion()))
                .toList();
    }

    /** 고친 반응 목록(최근 확정부터). field를 주면 그 항목을 고친 반응만 */
    @Transactional(readOnly = true)
    public PageResult<Change> changes(LocalDate from, LocalDate to, String model, String promptVersion, String field,
                                      int page, int size) {
        List<Change> all = new ArrayList<>(filter(repo.latestSlim(start(from), end(to)), model, promptVersion).stream()
                .filter(f -> f.getAiCode() != null && f.isModified())
                .map(AiAccuracyService::change)
                .filter(c -> field == null || field.isBlank()
                        || c.diffs().stream().anyMatch(d -> d.field().equals(field)))
                .toList());
        Collections.reverse(all);
        int s = Math.clamp(size, 1, 100);
        int p = Math.max(0, page);
        int start = (int) Math.min((long) p * s, all.size());
        return new PageResult<>(all.subList(start, Math.min(start + s, all.size())), p, s, all.size(),
                (all.size() + s - 1) / s);
    }

    private static Change change(AiFeedback f) {
        return new Change(f.getId(), f.getCreatedAt().toString(), f.getExamId(), cardName(f.getCardNo()),
                f.getResponseNo(), f.getUserId(), f.getAiCode(), f.getCode(),
                diff(f.getAiCode(), f.getCode()).stream()
                        .map(d -> new Diff(FIELD_NAMES.getOrDefault(d[0], d[0]), d[1], d[2])).toList());
    }

    private static String cardName(int no) {
        return no >= 1 && no <= 10 ? "카드 " + ROMAN.get(no - 1) : "?";
    }

    @Transactional(readOnly = true)
    public Stats stats(LocalDate from, LocalDate to, String model, String promptVersion) {
        List<AiFeedback> all = filter(repo.latestSlim(start(from), end(to)), model, promptVersion);
        List<AiFeedback> rows = all.stream().filter(f -> f.getAiCode() != null).toList();
        long n = rows.size();

        Map<String, Long> fieldCount = new LinkedHashMap<>();
        for (String f : FIELDS) {
            fieldCount.put(f, 0L);
        }
        Map<String, long[]> dirs = new LinkedHashMap<>();
        Map<String, java.util.Set<Long>> dirUsers = new LinkedHashMap<>();
        for (AiFeedback f : rows) {
            if (!f.isModified()) {
                continue;
            }
            for (String[] d : diff(f.getAiCode(), f.getCode())) {
                fieldCount.merge(d[0], 1L, Long::sum);
                String key = d[0] + "\u0000" + d[1] + "\u0000" + d[2];
                dirs.computeIfAbsent(key, k -> new long[1])[0]++;
                dirUsers.computeIfAbsent(key, k -> new java.util.HashSet<>()).add(f.getUserId());
            }
        }
        List<Direction> directions = dirs.entrySet().stream().map(e -> {
            String[] k = e.getKey().split("\u0000", -1);
            return new Direction(FIELD_NAMES.getOrDefault(k[0], k[0]), k[1], k[2], e.getValue()[0],
                    dirUsers.get(e.getKey()).size());
        }).sorted(Comparator.comparing(Direction::users).thenComparing(Direction::count).reversed()).limit(15).toList();

        List<Rate> confidence = new ArrayList<>();
        for (double[] b : CONF_BUCKETS) {
            List<AiFeedback> in = rows.stream()
                    .filter(f -> f.getConfidence() != null && f.getConfidence() >= b[0] && f.getConfidence() < b[1]).toList();
            confidence.add(Rate.of(String.format("%.2f~%.2f", b[0], Math.min(b[1], 1)), in.size(),
                    in.stream().filter(f -> !f.isModified()).count()));
        }

        // 칸 정확도(10칸): 반응마다 고치지 않은 칸 수
        long cells = n * FIELDS.length;
        long kept = rows.stream().mapToLong(f -> FIELDS.length - changedFields(f)).sum();
        List<Rate> fieldAccuracy = new ArrayList<>();
        for (String f : FIELDS) {
            fieldAccuracy.add(Rate.of(FIELD_NAMES.get(f), n, n - fieldCount.get(f)));
        }
        fieldAccuracy.sort(Comparator.comparingLong(Rate::count)); // 낮은 칸부터 개선하므로 정확도가 낮은 순
        String trendUnit = trendUnit(rows);

        return new Stats(from == null ? null : from.toString(), to == null ? null : to.toString(), all.size(),
                Rate.of("수락률", n, rows.stream().filter(f -> !f.isModified()).count()),
                Rate.of("AI 제안 없음", all.size(), all.size() - n),
                Rate.of("규칙 불일치", n, rows.stream().filter(f -> f.getRuleIssues() > 0).count()),
                Rate.of("칸 정확도", cells, kept),
                trendUnit,
                trend(rows, trendUnit),
                versionCells(rows),
                fieldAccuracy,
                group(rows, f -> cardName(f.getCardNo()),
                        f -> f.isModified(), true),
                confidence,
                group(rows, AiAccuracyService::versionName,
                        f -> !f.isModified(), false),
                group(all, f -> "사용자 " + (f.getUserId() == null ? "-" : f.getUserId()), f -> true, false).stream()
                        .map(r -> Rate.of(r.label(), all.size(), r.total())).toList(),
                directions);
    }

    /** AI 초안에서 고친 칸 수(10칸 중). 부호를 읽지 못하면 10칸 모두 고친 것으로 센다 */
    static int changedFields(AiFeedback f) {
        if (!f.isModified()) {
            return 0;
        }
        List<String[]> d = diff(f.getAiCode(), f.getCode());
        if (!d.isEmpty() && "읽기 실패".equals(d.get(0)[0])) {
            return FIELDS.length;
        }
        return d.size();
    }

    /** 기록 기간이 60일 이하면 일 단위, 넘으면 주 단위 */
    static String trendUnit(List<AiFeedback> rows) {
        LocalDate min = null;
        LocalDate max = null;
        for (AiFeedback f : rows) {
            LocalDate d = f.getCreatedAt().toLocalDate();
            min = min == null || d.isBefore(min) ? d : min;
            max = max == null || d.isAfter(max) ? d : max;
        }
        return min != null && java.time.temporal.ChronoUnit.DAYS.between(min, max) > TREND_DAY_LIMIT ? "week" : "day";
    }

    /** 날짜(또는 주)별 칸 정확도. 기록이 없는 날은 넣지 않는다 */
    static List<Point> trend(List<AiFeedback> rows, String unit) {
        Map<LocalDate, long[]> m = new TreeMap<>();
        for (AiFeedback f : rows) {
            LocalDate d = f.getCreatedAt().toLocalDate();
            if ("week".equals(unit)) {
                d = d.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
            }
            long[] c = m.computeIfAbsent(d, k -> new long[3]);
            c[0]++;
            c[1] += FIELDS.length;
            c[2] += FIELDS.length - changedFields(f);
        }
        return m.entrySet().stream().map(e -> {
            long[] c = e.getValue();
            return new Point(e.getKey().toString(), c[0], c[1], c[2], Rate.of("", c[1], c[2]).rate());
        }).toList();
    }

    /** "gpt-6.1-terra / v7". 더미("dummy-v1")처럼 숫자가 아닌 버전에는 v를 붙이지 않는다 */
    private static String versionName(AiFeedback f) {
        String v = f.getPromptVersion();
        return f.getAiModel() + " / " + (v == null ? "v-" : v.matches("\\d+") ? "v" + v : v);
    }

    /** 모델·프롬프트 버전별 칸 정확도(반응 많은 순) */
    static List<Rate> versionCells(List<AiFeedback> rows) {
        Map<String, long[]> m = new LinkedHashMap<>();
        for (AiFeedback f : rows) {
            String key = versionName(f);
            long[] c = m.computeIfAbsent(key, k -> new long[3]);
            c[0]++;
            c[1] += FIELDS.length;
            c[2] += FIELDS.length - changedFields(f);
        }
        return m.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]))
                .map(e -> Rate.of(e.getKey(), e.getValue()[1], e.getValue()[2])).toList();
    }

    /** 키별 (건수, 조건에 맞는 수). sortByKey면 키 순서, 아니면 건수 많은 순 */
    private static List<Rate> group(List<AiFeedback> rows, Function<AiFeedback, String> key,
                                    java.util.function.Predicate<AiFeedback> hit, boolean sortByKey) {
        Map<String, long[]> m = sortByKey ? new TreeMap<>(Comparator.comparingInt(AiAccuracyService::cardOrder))
                : new LinkedHashMap<>();
        for (AiFeedback f : rows) {
            long[] c = m.computeIfAbsent(key.apply(f), k -> new long[2]);
            c[0]++;
            if (hit.test(f)) {
                c[1]++;
            }
        }
        List<Rate> out = new ArrayList<>(m.entrySet().stream().map(e -> Rate.of(e.getKey(), e.getValue()[0],
                e.getValue()[1])).toList());
        if (!sortByKey) {
            out.sort(Comparator.comparing(Rate::total).reversed());
        }
        return out;
    }

    private static int cardOrder(String label) {
        int i = ROMAN.indexOf(label.replace("카드 ", ""));
        return i < 0 ? 99 : i;
    }

    /** 두 부호에서 달라진 항목: {항목, AI 값, 확정 값}. 읽지 못하면 {"읽기 실패"} */
    static List<String[]> diff(String aiCode, String finalCode) {
        CodeLine a;
        CodeLine b;
        try {
            a = CodeLine.parseForCalculation(aiCode);
            b = CodeLine.parseForCalculation(finalCode);
        } catch (RuntimeException e) {
            return List.<String[]>of(new String[]{"읽기 실패", aiCode, finalCode});
        }
        List<String[]> out = new ArrayList<>();
        for (String f : FIELDS) {
            String x = value(a, f);
            String y = value(b, f);
            if (!Objects.equals(x, y)) {
                out.add(new String[]{f, x, y});
            }
        }
        return out;
    }

    private static String value(CodeLine c, String field) {
        return switch (field) {
            case "location" -> c.location;
            case "space" -> c.space ? "S" : "없음";
            case "dq" -> c.dq;
            case "determinants" -> String.join(".", c.determinants.stream().sorted().toList());
            case "fq" -> c.fq;
            case "pair" -> c.pair ? "(2)" : "없음";
            case "contents" -> String.join(",", c.contents.stream().sorted().toList());
            case "popular" -> c.popular ? "P" : "없음";
            case "z" -> c.z == null ? "없음" : String.format("%.1f", c.z);
            case "specials" -> {
                List<String> s = c.specials.stream().filter(x -> !x.equals("GHR") && !x.equals("PHR")).sorted().toList();
                yield s.isEmpty() ? "없음" : String.join(",", s);
            }
            default -> "";
        };
    }
}

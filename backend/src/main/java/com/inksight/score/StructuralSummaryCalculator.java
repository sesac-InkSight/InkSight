package com.inksight.score;

import com.inksight.coding.CodeLine;
import com.inksight.exam.ExamDocument.Summary;
import com.inksight.refdata.ReferenceData;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 구조적 요약 계산(규칙 기반, AI 사용 안 함). 확정된 부호 한 줄들로 빈도, 비율, 백분율, 특수지표를 계산한다.
 * 공식은 private-data/score-spec.md를 따른다. Zest, D 점수 환산표와 특수지표 조건은 score-tables.json에서 읽는다.
 * 나이는 받지 않으므로 성인 기준을 쓴다.
 */
@Component
public class StructuralSummaryCalculator {
    private static final List<String> CARD_ORDER = List.of("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X");
    private static final Set<String> LATE_CARDS = Set.of("VIII", "IX", "X");
    private static final List<String> DETS = List.of("M", "FM", "m", "FC", "CF", "C", "Cn", "FC'", "C'F", "C'",
            "FT", "TF", "T", "FV", "VF", "V", "FY", "YF", "Y", "Fr", "rF", "FD", "F");
    private static final Set<String> CHROMATIC = Set.of("FC", "CF", "C");
    private static final Set<String> SHADING = Set.of("FC'", "C'F", "C'", "FT", "TF", "T", "FV", "VF", "V", "FY",
            "YF", "Y");
    private static final List<String> CONTENT_ORDER = List.of("H", "(H)", "Hd", "(Hd)", "Hx", "A", "(A)", "Ad",
            "(Ad)", "An", "Art", "Ay", "Bl", "Bt", "Cg", "Cl", "Ex", "Fd", "Fi", "Ge", "Hh", "Ls", "Na", "Sc", "Sx",
            "Xy", "Id");
    private static final List<String> SPECIAL_ORDER = List.of("DV1", "DV2", "INCOM1", "INCOM2", "DR1", "DR2",
            "FABCOM1", "FABCOM2", "ALOG", "CONTAM", "AB", "AG", "COP", "CP", "GHR", "PHR", "MOR", "PER", "PSV");
    private static final Map<String, Integer> DEFAULT_WSUM6 = new LinkedHashMap<>();
    private static final String[] PTI_LABELS = {
        "XA%<.70 & WDA%<.75", "X-%>.29", "Lvl2>2 & FAB2>0",
        "R<17 & WSum6>12 | R>16 & WSum6>17", "M->1 | X-%>.40"
    };
    private static final String[] DEPI_LABELS = {
        "SumV>0 | FD>2", "ColShd>0 | S>2", "3r+(2)/R>.44 & Fr+rF=0 | 3r+(2)/R<.33",
        "Afr<.46 | Blends<4", "SumShading>FM+m | SumC'>2", "MOR>2 | 2AB+Art+Ay>3", "COP<2 | Isolate/R>.24"
    };
    private static final String[] CDI_LABELS = {
        "EA<6 | AdjD<0", "COP<2 & AG<2", "WSumC<2.5 | Afr<.46", "p>a+1 | PureH<2", "SumT>1 | Isolate/R>.24 | Fd>0"
    };
    private static final String[] SCON_LABELS = {
        "SumV+FD>2", "ColShd>0", "3r+(2)/R<.31 | >.44", "MOR>3", "Zd>±3.5", "es>EA",
        "CF+C>FC", "X+%<.70", "S>3", "P<3 | P>8", "PureH<2", "R<17"
    };
    private static final String[] HVI_LABELS = {
        "Zf>12", "Zd>+3.5", "S>3", "H+(H)+Hd+(Hd)>6", "(H)+(A)+(Hd)+(Ad)>3", "H+A:Hd+Ad<4:1", "Cg>3"
    };
    private static final String[] OBS_LABELS = {
        "Dd>3", "Zf>12", "Zd>+3.0", "P>7", "FQ+>1"
    };

    static {
        DEFAULT_WSUM6.put("DV1", 1);
        DEFAULT_WSUM6.put("DV2", 2);
        DEFAULT_WSUM6.put("INCOM1", 2);
        DEFAULT_WSUM6.put("INCOM2", 4);
        DEFAULT_WSUM6.put("DR1", 3);
        DEFAULT_WSUM6.put("DR2", 6);
        DEFAULT_WSUM6.put("FABCOM1", 4);
        DEFAULT_WSUM6.put("FABCOM2", 7);
        DEFAULT_WSUM6.put("ALOG", 5);
        DEFAULT_WSUM6.put("CONTAM", 7);
    }

    private final ReferenceData ref;
    private final IndexEvaluator indices;

    public StructuralSummaryCalculator(ReferenceData ref, IndexEvaluator indices) {
        this.ref = ref;
        this.indices = indices;
    }

    public record Item(String card, String code) {}

    public ExamSummaryDto calculate(List<Item> items) {
        JsonNode tables = ref.get("score-tables.json");
//        Summary s = calculate(items, tables);
        ExamSummaryDto s = calculateSummary(items, tables);
        if (!ref.has("score-tables.json")) {
            String note = (s.getNote().isBlank() ? "" : s.getNote()) + "계산표(score-tables.json)가 없어 Zest, D 점수, 특수지표는 계산하지 않았습니다.";
            s.setNote(note);
        }
        return s;
    }

    // TODO : 요약표 로직이 전체 교체되면 제거
    /** 표를 직접 넘겨 계산한다(시험용). */
    Summary calculate(List<Item> items, JsonNode tables) {
        List<CodeLine> codes = new ArrayList<>();
        List<String> cards = new ArrayList<>();
        for (Item it : items) {
            codes.add(CodeLine.parseForCalculation(it.code()));
            cards.add(it.card());
        }
        Summary s = new Summary();
        Map<String, Object> v = s.getValues();
        int r = codes.size();

        // ── 상단부 ──
        int zf = 0;
        double zsum = 0;
        int w = 0;
        int d = 0;
        int dd = 0;
        int sCount = 0;
        for (CodeLine c : codes) {
            if (c.z != null) {
                zf++;
                zsum += c.z;
            }
            switch (c.location) {
                case "W" -> w++;
                case "D" -> d++;
                default -> dd++;
            }
            if (c.space) {
                sCount++;
            }
        }
        Double zest = zestOf(tables, zf);
        Double zd = zest == null ? null : zsum - zest;

        Map<String, Integer> dq = new LinkedHashMap<>();
        for (String q : List.of("+", "o", "v/+", "v")) {
            dq.put(q, (int) codes.stream().filter(c -> q.equals(c.dq)).count());
        }

        Map<String, Map<String, Integer>> fq = new LinkedHashMap<>();
        for (String group : List.of("FQx", "MQual", "W+D")) {
            Map<String, Integer> m = new LinkedHashMap<>();
            for (String q : List.of("+", "o", "u", "-", "none")) {
                m.put(q, 0);
            }
            fq.put(group, m);
        }
        for (CodeLine c : codes) {
            fq.get("FQx").merge(c.fq, 1, Integer::sum);
            if (c.hasDeterminant("M")) {
                fq.get("MQual").merge(c.fq, 1, Integer::sum);
            }
            if (!"Dd".equals(c.location)) {
                fq.get("W+D").merge(c.fq, 1, Integer::sum);
            }
        }

        // 결정인: 하단부 합계는 혼합반응 안의 결정인까지 모두 센다. 상단부 "단일"은 결정인이 하나인 반응만.
        Map<String, Integer> det = zeroMap(DETS);
        Map<String, Integer> single = zeroMap(DETS);
        List<String> blends = new ArrayList<>();
        int a = 0;
        int p = 0;
        int ma = 0;
        int mp = 0;
        int pairs = 0;
        int colShd = 0;
        for (CodeLine c : codes) {
            int chromatic = 0;
            int shading = 0;
            for (String x : c.determinants) {
                String base = CodeLine.baseOf(x);
                det.merge(base, 1, Integer::sum);
                chromatic += CHROMATIC.contains(base) ? 1 : 0;
                shading += SHADING.contains(base) ? 1 : 0;
                String act = CodeLine.activityOf(x);
                if (act != null) {
                    boolean isM = "M".equals(base);
                    if (act.contains("a")) {
                        a++;
                        ma += isM ? 1 : 0;
                    }
                    if (act.contains("p")) {
                        p++;
                        mp += isM ? 1 : 0;
                    }
                }
            }
            if (c.determinants.size() > 1) {
                blends.add(String.join(".", c.determinants));
                if (chromatic > 0 && shading > 0) {
                    colShd++;
                }
            } else if (c.determinants.size() == 1) {
                single.merge(CodeLine.baseOf(c.determinants.get(0)), 1, Integer::sum);
            }
            if (c.pair) {
                pairs++;
            }
        }

        Map<String, Integer> cont = zeroMap(CONTENT_ORDER);
        for (CodeLine c : codes) {
            for (String x : c.contents) {
                cont.merge(x, 1, Integer::sum);
            }
        }

        Map<String, Integer> sp = zeroMap(SPECIAL_ORDER);
        for (CodeLine c : codes) {
            for (String x : c.specials) {
                sp.merge(x, 1, Integer::sum);
            }
        }
        Map<String, Integer> weights = wsum6Weights(tables);
        int sum6 = 0;
        int lvl2 = 0;
        int wsum6 = 0;
        for (Map.Entry<String, Integer> e : weights.entrySet()) {
            int cnt = sp.getOrDefault(e.getKey(), 0);
            sum6 += cnt;
            wsum6 += cnt * e.getValue();
            if (e.getKey().endsWith("2")) {
                lvl2 += cnt;
            }
        }

        // ── 하단부 ──
        int f = det.get("F");
        int mCount = det.get("M");
        int fm = det.get("FM");
        int mm = det.get("m");
        int fc = det.get("FC");
        int cf = det.get("CF");
        int pureC = det.get("C");
        int cn = det.get("Cn");
        double wsumC = 0.5 * fc + 1.0 * cf + 1.5 * pureC;
        int sumCp = det.get("FC'") + det.get("C'F") + det.get("C'");
        int sumT = det.get("FT") + det.get("TF") + det.get("T");
        int sumV = det.get("FV") + det.get("VF") + det.get("V");
        int sumY = det.get("FY") + det.get("YF") + det.get("Y");
        double ea = mCount + wsumC;
        int ebRight = sumCp + sumT + sumV + sumY;
        int es = fm + mm + ebRight;
        int adjEs = es - Math.max(mm - 1, 0) - Math.max(sumY - 1, 0);
        Integer dScore = dScoreOf(tables, ea - es);
        Integer adjD = dScoreOf(tables, ea - adjEs);
        Double lambda = r - f == 0 ? null : (double) f / (r - f);
        Double ebPer = ebPer(mCount, wsumC, ea, lambda);

        int early = (int) cards.stream().filter(c -> !LATE_CARDS.contains(c)).count();
        int late = r - early;
        Double afr = early == 0 ? null : (double) late / early;
        Map<String, Integer> fqx = fq.get("FQx");
        Map<String, Integer> fqwd = fq.get("W+D");
        int wd = w + d;
        Double xa = ratio(fqx.get("+") + fqx.get("o") + fqx.get("u"), r);
        Double wda = ratio(fqwd.get("+") + fqwd.get("o") + fqwd.get("u"), wd);
        Double xMinus = ratio(fqx.get("-"), r);
        Double xPlus = ratio(fqx.get("+") + fqx.get("o"), r);
        Double xu = ratio(fqx.get("u"), r);
        int sMinus = (int) codes.stream().filter(c -> c.space && "-".equals(c.fq)).count();
        int popular = (int) codes.stream().filter(c -> c.popular).count();
        int mMinus = (int) codes.stream().filter(c -> c.hasDeterminant("M") && "-".equals(c.fq)).count();
        int mNone = (int) codes.stream().filter(c -> c.hasDeterminant("M") && "none".equals(c.fq)).count();
        int humanCont = cont.get("H") + cont.get("(H)") + cont.get("Hd") + cont.get("(Hd)");
        int reflections = det.get("Fr") + det.get("rF");
        Double ego = ratio(3 * reflections + pairs, r);
        Double iso = r == 0 ? null : (cont.get("Bt") + 2.0 * cont.get("Cl") + cont.get("Ge") + cont.get("Ls")
                + 2.0 * cont.get("Na")) / r;
        int intellect = 2 * sp.get("AB") + cont.get("Art") + cont.get("Ay");

        // 핵심
        v.put("R", r);
        v.put("L", show(lambda));
        v.put("EB", fmt(mCount) + ":" + fmt(wsumC));
        v.put("EA", fmt(ea));
        v.put("EBPer", ebPer == null ? "N/A" : fmt(ebPer));
        v.put("eb", (fm + mm) + ":" + ebRight);
        v.put("es", es);
        v.put("D", dScore == null ? "-" : signed(dScore));
        v.put("Adj es", adjEs);
        v.put("Adj D", adjD == null ? "-" : signed(adjD));
        v.put("FM", fm);
        v.put("m", mm);
        v.put("SumC'", sumCp);
        v.put("SumT", sumT);
        v.put("SumV", sumV);
        v.put("SumY", sumY);
        // 관념
        v.put("a:p", a + ":" + p);
        v.put("Ma:Mp", ma + ":" + mp);
        v.put("2AB+Art+Ay", intellect);
        v.put("MOR", sp.get("MOR"));
        v.put("Sum6", sum6);
        v.put("Lv2", lvl2);
        v.put("WSum6", wsum6);
        v.put("M-", mMinus);
        v.put("Mnone", mNone);
        // 정서
        v.put("FC:CF+C", fc + ":" + (cf + pureC + cn));
        v.put("Pure C", pureC);
        v.put("SumC':WSumC", sumCp + ":" + fmt(wsumC));
        v.put("Afr", show(afr));
        v.put("S", sCount);
        v.put("Blends:R", blends.size() + ":" + r);
        v.put("CP", sp.get("CP"));
        // 중재
        v.put("XA%", show(xa));
        v.put("WDA%", show(wda));
        v.put("X-%", show(xMinus));
        v.put("S-", sMinus);
        v.put("P", popular);
        v.put("X+%", show(xPlus));
        v.put("Xu%", show(xu));
        // 처리
        v.put("Zf", zf);
        v.put("ZSum", fmt(zsum));
        v.put("Zest", zest == null ? "-" : fmt(zest));
        v.put("Zd", zd == null ? "-" : signedNum(zd));
        v.put("W:D:Dd", w + ":" + d + ":" + dd);
        v.put("W:M", w + ":" + mCount);
        v.put("PSV", sp.get("PSV"));
        v.put("DQ+", dq.get("+"));
        v.put("DQv", dq.get("v"));
        // 대인관계
        v.put("COP", sp.get("COP"));
        v.put("AG", sp.get("AG"));
        v.put("GHR:PHR", sp.get("GHR") + ":" + sp.get("PHR"));
        v.put("Food", cont.get("Fd"));
        v.put("Human Cont", humanCont);
        v.put("Pure H", cont.get("H"));
        v.put("PER", sp.get("PER"));
        v.put("Isol Index", show(iso));
        // 자기지각
        v.put("3r+(2)/R", show(ego));
        v.put("Fr+rF", reflections);
        v.put("FD", det.get("FD"));
        v.put("An+Xy", cont.get("An") + cont.get("Xy"));
        v.put("H:(H)+Hd+(Hd)", cont.get("H") + ":" + (cont.get("(H)") + cont.get("Hd") + cont.get("(Hd)")));

        // 상단부 빈도
        Map<String, Object> location = new LinkedHashMap<>();
        location.put("Zf", zf);
        location.put("ZSum", fmt(zsum));
        location.put("Zest", zest == null ? "-" : fmt(zest));
        location.put("W", w);
        location.put("D", d);
        location.put("W+D", wd);
        location.put("Dd", dd);
        location.put("S", sCount);
        Map<String, Object> upper = new LinkedHashMap<>();
        upper.put("반응영역", location);
        upper.put("발달질", dq);
        upper.put("형태질", fq);
        upper.put("혼합반응", blends);
        upper.put("단일 결정인", single);
        upper.put("쌍반응", pairs);
        upper.put("반응내용", cont);
        upper.put("특수점수", sp);
        v.put("상단부", upper);

        // 특수지표 변수(이름은 score-tables.json 조건식과 맞춘다)
        Map<String, Double> x = new HashMap<>();
        det.forEach((k, n) -> x.put("det_" + k, (double) n));
        cont.forEach((k, n) -> x.put("cont_" + k.replace("(", "p").replace(")", ""), (double) n));
        sp.forEach((k, n) -> x.put("ss_" + k, (double) n));
        x.put("R", (double) r);
        x.put("XAperc", xa);
        x.put("WDAperc", wda);
        x.put("XminusPerc", xMinus);
        x.put("XplusPerc", xPlus);
        x.put("Lvl2", (double) lvl2);
        x.put("WSum6", (double) wsum6);
        x.put("Mminus", (double) mMinus);
        x.put("SumV", (double) sumV);
        x.put("SumT", (double) sumT);
        x.put("SumCp", (double) sumCp);
        x.put("SumShading", (double) ebRight);
        x.put("FD", (double) det.get("FD"));
        x.put("FM", (double) fm);
        x.put("m", (double) mm);
        x.put("FC", (double) fc);
        x.put("CF", (double) cf);
        x.put("C", (double) pureC);
        x.put("ColShdBlends", (double) colShd);
        x.put("S", (double) sCount);
        x.put("EgoIndex", ego);
        x.put("FrrF", (double) reflections);
        x.put("Afr", afr);
        x.put("Blends", (double) blends.size());
        x.put("MOR", (double) sp.get("MOR"));
        x.put("Intellect", (double) intellect);
        x.put("COP", (double) sp.get("COP"));
        x.put("AG", (double) sp.get("AG"));
        x.put("IsoIndex", iso);
        x.put("EA", ea);
        x.put("es", (double) es);
        x.put("AdjD", adjD == null ? null : (double) adjD);
        x.put("WSumC", wsumC);
        x.put("a", (double) a);
        x.put("p", (double) p);
        x.put("PureH", (double) cont.get("H"));
        x.put("Food", (double) cont.get("Fd"));
        x.put("Zd", zd);
        x.put("Zf", (double) zf);
        x.put("P", (double) popular);
        x.put("Dd", (double) dd);
        x.put("FQx_plus", (double) fqx.get("+"));
        v.putAll(indices.evaluate(tables.path("indices"), x, s.getNotes()));

        if (r < 14) {
            s.getNotes().add("반응 수(R)가 14개 미만입니다. 해석 타당도를 확인해 주세요.");
        }
        return s;
    }

    /** 표를 기준으로 직접 검색하여 DTO 반환. calculate(List<Item> items, JsonNode tables) 함수를 기반으로 제작 */
    ExamSummaryDto calculateSummary(List<Item> items, JsonNode tables) {
        List<CodeLine> codes = new ArrayList<>();
        List<String> cards = new ArrayList<>();
        for (Item it : items) {
            codes.add(CodeLine.parseForCalculation(it.code()));
            cards.add(it.card());
        }

        int r = codes.size();

        ExamSummaryDto summaryDto = new ExamSummaryDto();

        // ── 상단부 ──
        int zf = 0;
        double zsum = 0;
        int w = 0;
        int d = 0;
        int dd = 0;
        int sCount = 0;
        for (CodeLine c : codes) {
            if (c.z != null) {
                zf++;
                zsum += c.z;
            }
            switch (c.location) {
                case "W" -> w++;
                case "D" -> d++;
                default -> dd++;
            }
            if (c.space) {
                sCount++;
            }
        }
        Double zest = zestOf(tables, zf);
        Double zd = zest == null ? null : zsum - zest;

        Map<String, Integer> dq = new LinkedHashMap<>();
        for (String q : List.of("+", "o", "v/+", "v")) {
            dq.put(q, (int) codes.stream().filter(c -> q.equals(c.dq)).count());
        }

        Map<String, Map<String, Integer>> fq = new LinkedHashMap<>();
        for (String group : List.of("FQx", "MQual", "W+D")) {
            Map<String, Integer> m = new LinkedHashMap<>();
            for (String q : List.of("+", "o", "u", "-", "none")) {
                m.put(q, 0);
            }
            fq.put(group, m);
        }
        for (CodeLine c : codes) {
            fq.get("FQx").merge(c.fq, 1, Integer::sum);
            if (c.hasDeterminant("M")) {
                fq.get("MQual").merge(c.fq, 1, Integer::sum);
            }
            if (!"Dd".equals(c.location)) {
                fq.get("W+D").merge(c.fq, 1, Integer::sum);
            }
        }

        // 결정인: 하단부 합계는 혼합반응 안의 결정인까지 모두 센다. 상단부 "단일"은 결정인이 하나인 반응만.
        Map<String, Integer> det = zeroMap(DETS);
        Map<String, Integer> single = zeroMap(DETS);
        List<String> blends = new ArrayList<>();
        int a = 0;
        int p = 0;
        int ma = 0;
        int mp = 0;
        int pairs = 0;
        int colShd = 0;
        for (CodeLine c : codes) {
            int chromatic = 0;
            int shading = 0;
            for (String x : c.determinants) {
                String base = CodeLine.baseOf(x);
                det.merge(base, 1, Integer::sum);
                chromatic += CHROMATIC.contains(base) ? 1 : 0;
                shading += SHADING.contains(base) ? 1 : 0;
                String act = CodeLine.activityOf(x);
                if (act != null) {
                    boolean isM = "M".equals(base);
                    if (act.contains("a")) {
                        a++;
                        ma += isM ? 1 : 0;
                    }
                    if (act.contains("p")) {
                        p++;
                        mp += isM ? 1 : 0;
                    }
                }
            }
            if (c.determinants.size() > 1) {
                blends.add(String.join(".", c.determinants));
                if (chromatic > 0 && shading > 0) {
                    colShd++;
                }
            } else if (c.determinants.size() == 1) {
                single.merge(CodeLine.baseOf(c.determinants.get(0)), 1, Integer::sum);
            }
            if (c.pair) {
                pairs++;
            }
        }

        Map<String, Integer> cont = zeroMap(CONTENT_ORDER);
        for (CodeLine c : codes) {
            for (String x : c.contents) {
                cont.merge(x, 1, Integer::sum);
            }
        }

        Map<String, Integer> sp = zeroMap(SPECIAL_ORDER);
        for (CodeLine c : codes) {
            for (String x : c.specials) {
                sp.merge(x, 1, Integer::sum);
            }
        }
        Map<String, Integer> weights = wsum6Weights(tables);
        int sum6 = 0;
        int lvl2 = 0;
        int wsum6 = 0;
        for (Map.Entry<String, Integer> e : weights.entrySet()) {
            int cnt = sp.getOrDefault(e.getKey(), 0);
            sum6 += cnt;
            wsum6 += cnt * e.getValue();
            if (e.getKey().endsWith("2")) {
                lvl2 += cnt;
            }
        }

        // ── 하단부 ──
        int f = det.get("F");
        int mCount = det.get("M");
        int fm = det.get("FM");
        int mm = det.get("m");
        int fc = det.get("FC");
        int cf = det.get("CF");
        int pureC = det.get("C");
        int cn = det.get("Cn");
        double wsumC = 0.5 * fc + 1.0 * cf + 1.5 * pureC;
        int sumCp = det.get("FC'") + det.get("C'F") + det.get("C'");
        int sumT = det.get("FT") + det.get("TF") + det.get("T");
        int sumV = det.get("FV") + det.get("VF") + det.get("V");
        int sumY = det.get("FY") + det.get("YF") + det.get("Y");
        double ea = mCount + wsumC;
        int ebRight = sumCp + sumT + sumV + sumY;
        int es = fm + mm + ebRight;
        int adjEs = es - Math.max(mm - 1, 0) - Math.max(sumY - 1, 0);
        Integer dScore = dScoreOf(tables, ea - es);
        Integer adjD = dScoreOf(tables, ea - adjEs);
        Double lambda = r - f == 0 ? null : (double) f / (r - f);
        Double ebPer = ebPer(mCount, wsumC, ea, lambda);

        int early = (int) cards.stream().filter(c -> !LATE_CARDS.contains(c)).count();
        int late = r - early;
        Double afr = early == 0 ? null : (double) late / early;
        Map<String, Integer> fqx = fq.get("FQx");
        Map<String, Integer> fqwd = fq.get("W+D");
        int wd = w + d;
        Double xa = ratio(fqx.get("+") + fqx.get("o") + fqx.get("u"), r);
        Double wda = ratio(fqwd.get("+") + fqwd.get("o") + fqwd.get("u"), wd);
        Double xMinus = ratio(fqx.get("-"), r);
        Double xPlus = ratio(fqx.get("+") + fqx.get("o"), r);
        Double xu = ratio(fqx.get("u"), r);
        int sMinus = (int) codes.stream().filter(c -> c.space && "-".equals(c.fq)).count();
        int popular = (int) codes.stream().filter(c -> c.popular).count();
        int mMinus = (int) codes.stream().filter(c -> c.hasDeterminant("M") && "-".equals(c.fq)).count();
        int mNone = (int) codes.stream().filter(c -> c.hasDeterminant("M") && "none".equals(c.fq)).count();
        int humanCont = cont.get("H") + cont.get("(H)") + cont.get("Hd") + cont.get("(Hd)");
        int reflections = det.get("Fr") + det.get("rF");
        Double ego = ratio(3 * reflections + pairs, r);
        Double iso = r == 0 ? null : (cont.get("Bt") + 2.0 * cont.get("Cl") + cont.get("Ge") + cont.get("Ls")
            + 2.0 * cont.get("Na")) / r;
        int intellect = 2 * sp.get("AB") + cont.get("Art") + cont.get("Ay");

        // -- 특수지표 --
        // 비율은 손채점과 결과를 맞추려고 소수 둘째 자리로 반올림한 뒤 비교한다.
        // (예: XA% 0.705 는 .71 로 기록되므로 "< .70" 에 해당하지 않아야 한다)
        Double xaR = round3(xa);
        Double wdaR = round3(wda);
        Double xMinusR = round3(xMinus);
        Double xPlusR = round3(xPlus);
        Double afrR = round3(afr);
        Double egoR = round3(ego);
        Double isoR = round3(iso);

        int fd = det.get("FD");
        int cop = sp.get("COP");
        int mor = sp.get("MOR");
        int fqPlus = fqx.get("+");
        int pureH = cont.get("H");
        // HVI 7번: H+A : Hd+Ad (괄호 내용 포함)
        int hPlusA = cont.get("H") + cont.get("(H)") + cont.get("A") + cont.get("(A)");
        int hdPlusAd = cont.get("Hd") + cont.get("(Hd)") + cont.get("Ad") + cont.get("(Ad)");
        // HVI 6번: (H)+(A)+(Hd)+(Ad)
        int parenContent = cont.get("(H)") + cont.get("(A)") + cont.get("(Hd)") + cont.get("(Ad)");

        // PTI: 해당 개수를 그대로 기록한다 (0~5)
        boolean[] pti = {
            lt(xaR, .70) && lt(wdaR, .75),
            gt(xMinusR, .29),
            lvl2 > 2 && sp.getOrDefault("FAB2", 0) > 0,
            (r < 17 && wsum6 > 12) || (r > 16 && wsum6 > 17),
            mMinus > 1 || gt(xMinusR, .40),
        };

        // DEPI: 5개 이상이면 양성
        boolean[] depi = {
            sumV > 0 || fd > 2,
            colShd > 0 || sCount > 2,
            (gt(egoR, .44) && reflections == 0) || lt(egoR, .33),
            lt(afrR, .46) || blends.size() < 4,
            ebRight > fm + mm || sumCp > 2,    // ebRight = SumShading (C' + T + V + Y)
            mor > 2 || intellect > 3,
            cop < 2 || gt(isoR, .24),          // "또는" (CDI 2번의 "그리고"와 다름)
        };

        // CDI: 4개 이상이면 양성
        boolean[] cdi = {
            ea < 6 || (adjD != null && adjD < 0),
            cop < 2 && sp.get("AG") < 2,       // "그리고"
            wsumC < 2.5 || lt(afrR, .46),
            p > a + 1 || pureH < 2,
            sumT > 1 || gt(isoR, .24) || cont.get("Fd") > 0,
        };

        // S-CON: 8개 이상이면 양성 (15세 이상에만 적용)
        boolean[] scon = {
            sumV + fd > 2,
            colShd > 0,
            lt(egoR, .31) || gt(egoR, .44),
            mor > 3,
            zd != null && (zd > 3.5 || zd < -3.5),
            es > ea,
            cf + pureC > fc,
            lt(xPlusR, .70),
            sCount > 3,
            popular < 3 || popular > 8,
            pureH < 2,
            r < 17,
        };

        // HVI: 필수 조건(T 계열 = 0)을 충족하고 나머지 7개 중 4개 이상이면 양성
        boolean hviRequired = sumT == 0;
        boolean[] hvi = {
            zf > 12,
            zd != null && zd > 3.5,
            sCount > 3,
            humanCont > 6,
            parenContent > 3,
            hPlusA < 4 * hdPlusAd,             // H+A : Hd+Ad < 4 : 1 (나눗셈 대신 곱셈으로 0 나누기 회피)
            cont.get("Cg") > 3,
        };

        // OBS: 아래 네 규칙 중 하나라도 맞으면 양성
        boolean[] obs = {
            dd > 3,
            zf > 12,
            zd != null && zd > 3.0,
            popular > 7,
            fqPlus > 1,
        };
        int obsFirstFour = countTrue(obs[0], obs[1], obs[2], obs[3]);
        int obsAll = countTrue(obs);
        boolean obsPositive = obsAll == 5
            || (obsFirstFour >= 2 && fqPlus > 3)
            || (obsAll >= 3 && gt(xPlusR, .89))
            || (fqPlus > 3 && gt(xPlusR, .89));

        int ptiCount = countTrue(pti);
        int depiCount = countTrue(depi);
        int cdiCount = countTrue(cdi);
        int sconCount = countTrue(scon);
        int hviCount = countTrue(hvi);

        // 핵심
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("R", r);
        v.put("L", show(lambda));
        v.put("EB", Map.of("left", fmt(mCount), "right", fmt(wsumC)));
        v.put("EA", fmt(ea));
        v.put("EBPer", ebPer == null ? "N/A" : fmt(ebPer));
        v.put("eb", Map.of("left", (fm + mm), "right", ebRight));
        v.put("es", es);
        v.put("D", dScore == null ? "-" : signed(dScore));
        v.put("Adj es", adjEs);
        v.put("Adj D", adjD == null ? "-" : signed(adjD));
        v.put("FM", fm);
        v.put("m", mm);
        v.put("SumC'", sumCp);
        v.put("SumT", sumT);
        v.put("SumV", sumV);
        v.put("SumY", sumY);
        summaryDto.setCore(v);

        // 관념
        v = new HashMap<>();
        v.put("a:p", Map.of("left", a, "right", p));
        v.put("Ma:Mp", Map.of("left", ma, "right", mp));
        v.put("2AB+Art+Ay", intellect);
        v.put("MOR", sp.get("MOR"));
        v.put("Sum6", sum6);
        v.put("Lv2", lvl2);
        v.put("WSum6", wsum6);
        v.put("M-", mMinus);
        v.put("Mnone", mNone);
        summaryDto.setIdeation(v);

        // 정서
        v = new HashMap<>();
        v.put("FC:CF+C", Map.of("left", fc, "right", (cf + pureC + cn)));
        v.put("Pure C", pureC);
        v.put("SumC':WSumC", Map.of("left", sumCp, "right", fmt(wsumC)));
        v.put("Afr", show(afr));
        v.put("S", sCount);
        v.put("Blends:R", Map.of("left", blends.size(), "right", r));
        v.put("CP", sp.get("CP"));
        summaryDto.setAffect(v);

        // 중재
        v = new HashMap<>();
        v.put("XA%", show(xa));
        v.put("WDA%", show(wda));
        v.put("X-%", show(xMinus));
        v.put("S-", sMinus);
        v.put("P", popular);
        v.put("X+%", show(xPlus));
        v.put("Xu%", show(xu));
        summaryDto.setMediation(v);

        // 처리
        v = new HashMap<>();
        v.put("Zf", zf);
//        v.put("ZSum", fmt(zsum));
//        v.put("Zest", zest == null ? "-" : fmt(zest));
        v.put("W:D:Dd", w + ":" + d + ":" + dd);
        v.put("W:M", Map.of("left", w, "right", mCount));
        v.put("Zd", zd == null ? "-" : signedNum(zd));
        v.put("PSV", sp.get("PSV"));
        v.put("DQ+", dq.get("+"));
        v.put("DQv", dq.get("v"));
        summaryDto.setProcessing(v);

        // 대인관계
        v = new HashMap<>();
        v.put("COP", sp.get("COP"));
        v.put("AG", sp.get("AG"));
        v.put("a:p", Map.of("left", a, "right", p));
        v.put("Food", cont.get("Fd"));
        v.put("SumT", sumT);
        v.put("Human Cont", humanCont);
        v.put("Pure H", cont.get("H"));
        v.put("PER", sp.get("PER"));
        v.put("Iso Index", show(iso));
        v.put("GHR:PHR", Map.of("left", sp.get("GHR"), "right", sp.get("PHR")));
        summaryDto.setInterpersonal(v);

        // 자기지각
        v = new HashMap<>();
        v.put("3r+(2)/R", show(ego));
        v.put("Fr+rF", reflections);
        v.put("SumV", sumV);
        v.put("FD", det.get("FD"));
        v.put("An+Xy", cont.get("An") + cont.get("Xy"));
        v.put("H:(H)+Hd+(Hd)", Map.of("left", cont.get("H"), "right", (cont.get("(H)") + cont.get("Hd") + cont.get("(Hd)"))));
        summaryDto.setSelfPerception(v);

        // 특수지표
        v = new HashMap<>();
        // PTI 는 공식적인 양성 기준이 존재하지 않음. 관례상 4이상이면 문제가 있을 가능성이 있다고만 봄
        v.put("PTI", Map.of("score", ptiCount, "positive", ptiCount >= 4, "met", metLabels(pti, PTI_LABELS)));
        v.put("DEPI", Map.of("score", depiCount, "positive", depiCount >= 5, "met", metLabels(depi, DEPI_LABELS)));
        v.put("CDI", Map.of("score", cdiCount, "positive", cdiCount >= 4, "met", metLabels(cdi, CDI_LABELS)));
        v.put("S-CON", Map.of("score", sconCount, "positive", sconCount >= 8, "met", metLabels(scon, SCON_LABELS)));
        v.put("HVI", Map.of("positive", hviRequired && hviCount >= 4, "met", metLabels(hvi, HVI_LABELS)));
        v.put("OBS", Map.of("positive", obsPositive, "met", metLabels(obs, OBS_LABELS)));
        summaryDto.setSpecialIndices(v);

        // -- 상단부 빈도 --
        Map<String, Object> location = new LinkedHashMap<>();
        location.put("Zf", zf);
        location.put("ZSum", fmt(zsum));
        location.put("ZEst", zest == null ? "-" : fmt(zest));
        location.put("W", w);
        location.put("D", d);
        location.put("W+D", wd);
        location.put("Dd", dd);
        location.put("S", sCount);
        location.put("DQ", dq);

        // ── 접근 요약 ──
        Map<String, List<String>> approach = new LinkedHashMap<>();
        for (String card : CARD_ORDER) {
            approach.put(card, new ArrayList<>());
        }
        for (int i = 0; i < r; i++) {
            CodeLine c = codes.get(i);
            approach.computeIfAbsent(cards.get(i), k -> new ArrayList<>()).add(c.location + (c.space ? "S" : ""));
        }

        summaryDto.setLocation(location);
        summaryDto.setFq(new LinkedHashMap<>(fq));
        summaryDto.setDeterminants(Map.of("blends", blends, "single", single, "pair", pairs));
        summaryDto.setContents(new LinkedHashMap<>(cont));
        summaryDto.setApproach(new LinkedHashMap<>(approach));
        summaryDto.setSpecialScores(new LinkedHashMap<>(sp));

        if (r < 14) {
            summaryDto.setNote("반응 수(R)가 14개 미만입니다. 해석 타당도를 확인해 주세요.");
        }
        return summaryDto;
    }

    private static Map<String, Integer> zeroMap(List<String> keys) {
        Map<String, Integer> m = new LinkedHashMap<>();
        keys.forEach(k -> m.put(k, 0));
        return m;
    }

    /** EBPer: EA ≥ 4.0, L < 1.0, 차이가 EA 4–10이면 2.0 이상, 10 초과면 2.5 이상일 때만 계산 */
    private static Double ebPer(int m, double wsumC, double ea, Double lambda) {
        if (ea < 4.0 || lambda == null || lambda >= 1.0) {
            return null;
        }
        double diff = Math.abs(m - wsumC);
        if (diff < (ea > 10.0 ? 2.5 : 2.0)) {
            return null;
        }
        double lo = Math.min(m, wsumC);
        return lo == 0 ? null : Math.max(m, wsumC) / lo;
    }

    private static Double zestOf(JsonNode tables, int zf) {
        JsonNode z = tables.path("zest").path(String.valueOf(zf));
        return z.isNumber() ? z.asDouble() : null;
    }

    /** D 점수. 표(±15) 안이면 표대로, 밖이면 2.5점마다 1씩 늘린다. 표가 없으면 null */
    static Integer dScoreOf(JsonNode tables, double diff) {
        JsonNode table = tables.path("dScore");
        if (!table.isArray() || table.isEmpty()) {
            return null;
        }
        for (JsonNode row : table) {
            if (diff >= row.path("min").asDouble() && diff <= row.path("max").asDouble()) {
                return row.path("d").asInt();
            }
        }
        double abs = Math.abs(diff);
        return abs <= 2.5 ? 0 : (int) (Math.signum(diff) * Math.ceil((abs - 2.5) / 2.5));
    }

    private static Map<String, Integer> wsum6Weights(JsonNode tables) {
        JsonNode node = tables.path("wsum6Weights");
        if (!node.isObject()) {
            return DEFAULT_WSUM6;
        }
        Map<String, Integer> m = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : node.properties()) {
            m.put(e.getKey(), e.getValue().asInt());
        }
        return m;
    }

    private static Double ratio(int part, int whole) {
        return whole == 0 ? null : (double) part / whole;
    }

    /** 비율 표시: 소수 2자리, 정의되지 않으면 "-" */
    private static Object show(Double d) {
        return d == null ? "-" : round2(d);
    }

    private static String signed(int d) {
        return d > 0 ? "+" + d : String.valueOf(d);
    }

    private static String signedNum(double d) {
        return (d > 0 ? "+" : "") + fmt(d);
    }

    static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(round2(d));
    }

    static double round2(double d) {
        return Math.round(d * 100) / 100.0;
    }

    private static Double round3(Double v) {
        return v == null ? null
            : java.math.BigDecimal.valueOf(v).setScale(2, java.math.RoundingMode.HALF_UP).doubleValue();
    }

    /** 값이 없으면(분모 0 등) 조건을 충족하지 않은 것으로 본다. */
    private static boolean lt(Double v, double threshold) {
        return v != null && v < threshold;
    }

    private static boolean gt(Double v, double threshold) {
        return v != null && v > threshold;
    }

    private static int countTrue(boolean... flags) {
        int n = 0;
        for (boolean f : flags) {
            if (f) {
                n++;
            }
        }
        return n;
    }

    private static List<Boolean> toList(boolean... flags) {
        List<Boolean> list = new ArrayList<>(flags.length);
        for (boolean f : flags) {
            list.add(f);
        }
        return list;
    }

    private static List<String> metLabels(boolean[] flags, String[] labels) {
        List<String> met = new ArrayList<>();
        for (int i = 0; i < flags.length; i++) {
            if (flags[i]) {
                met.add(labels[i]);
            }
        }
        return met;
    }
}

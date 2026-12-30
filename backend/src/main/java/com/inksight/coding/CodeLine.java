package com.inksight.coding;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 반응 1개의 부호 한 줄. 예: {@code W+ Mpo (H),Cg 1.0 GHR}, {@code D+ FMa.FCo 2 A P 3.0 COP}
 *
 * <p>순서: 반응영역+발달질 → 결정인(혼합은 '.')+형태질 → 쌍반응 (2) → 반응내용 → P → Z → 특수점수</p>
 */
public final class CodeLine {
    public static final Set<String> LOCATIONS = Set.of("W", "D", "Dd");
    public static final List<String> DQS = List.of("v/+", "+", "o", "v");
    public static final Set<String> FQS = Set.of("+", "o", "u", "-", "none");
    public static final Set<String> DETERMINANTS = Set.of("M", "FM", "m", "F", "FC", "CF", "C", "Cn", "FC'", "C'F",
            "C'", "FT", "TF", "T", "FV", "VF", "V", "FY", "YF", "Y", "Fr", "rF", "FD");
    public static final Set<String> MOVEMENT = Set.of("M", "FM", "m");
    public static final Set<String> CONTENTS = Set.of("H", "(H)", "Hd", "(Hd)", "Hx", "A", "(A)", "Ad", "(Ad)",
            "An", "Art", "Ay", "Bl", "Bt", "Cg", "Cl", "Ex", "Fd", "Fi", "Ge", "Hh", "Ls", "Na", "Sc", "Sx", "Xy",
            "Id");
    public static final Set<String> SPECIALS = Set.of("DV1", "DV2", "DR1", "DR2", "INCOM1", "INCOM2", "FABCOM1",
            "FABCOM2", "CONTAM", "ALOG", "PSV", "AB", "AG", "COP", "MOR", "PER", "CP", "GHR", "PHR");
    /**
     * 워크북 표기 → 서비스 표기. 워크북은 수준 1을 숫자 없이(DV, DR, INC, FAB), 수준 2를 2를 붙여(DV2, DR2, INC2, FAB2) 쓴다.
     * 임상심리사가 워크북대로 입력해도 받고, 저장은 서비스 표기로 한다.
     */
    public static final Map<String, String> SPECIAL_ALIAS = Map.of("DV", "DV1", "DR", "DR1", "INC", "INCOM1",
            "INC2", "INCOM2", "FAB", "FABCOM1", "FAB2", "FABCOM2");

    private static final Pattern LOC = Pattern.compile("^(W|Dd[1-9]\\d?|D[1-9]\\d?|Dd|D)(S?)(v/\\+|\\+|o|v)$");
    private static final Pattern DET = Pattern.compile(
            "^(FM|M|m)(a-p|a|p)$|^(FC'|C'F|C'|FC|CF|Cn|C|FT|TF|T|FV|VF|V|FY|YF|Y|Fr|rF|FD|F)$");
    private static final Pattern Z = Pattern.compile("^\\d+(\\.\\d)?$");

    public String location;
    public String areaCode;
    public boolean space;
    public String dq;
    /** 결정인. 운동 결정인은 a/p 포함(예: Ma, FMp, ma-p) */
    public List<String> determinants = new ArrayList<>();
    public String fq = "none";
    public boolean pair;
    public List<String> contents = new ArrayList<>();
    public boolean popular;
    public Double z;
    public List<String> specials = new ArrayList<>();

    /** 결정인 이름만(a/p 제외) */
    public static String baseOf(String det) {
        Matcher m = DET.matcher(det);
        if (!m.matches()) {
            return det;
        }
        return m.group(1) != null ? m.group(1) : m.group(3);
    }

    /** 운동 결정인의 a/p (없으면 null) */
    public static String activityOf(String det) {
        Matcher m = DET.matcher(det);
        return m.matches() && m.group(1) != null ? m.group(2) : null;
    }

    public static boolean isDeterminant(String token) {
        return DET.matcher(token).matches();
    }

    /** 부호 문자열을 읽는다. 형식에 맞지 않으면 {@link CodeFormatException} */
    public static CodeLine parse(String text) {
        CodeLine code = parseForCalculation(text);
        code.validate();
        return code;
    }

    /** 채점 규칙의 경고와 별개로 구조적 요약에서 사용할 수 있는 부호를 읽는다. */
    public static CodeLine parseForCalculation(String text) {
        if (text == null || text.isBlank()) {
            throw new CodeFormatException("부호가 비어 있습니다.");
        }
        String[] raw = text.trim().replace(",", " ").split("\\s+");
        List<String> tokens = new ArrayList<>(List.of(raw));
        CodeLine c = new CodeLine();

        String locationToken = tokens.remove(0);
        if (!tokens.isEmpty() && DQS.contains(tokens.getFirst())) {
            locationToken += tokens.removeFirst();
        }
        // 워크북의 흰 공간 표기(DS5, DdS26)는 서비스 표기(D5S, Dd26S)로 바꿔 읽는다
        Matcher loc = LOC.matcher(locationToken.replaceFirst("^(Dd|D)S([1-9]\\d?)", "$1$2S"));
        if (!loc.matches()) {
            throw new CodeFormatException("반응영역과 발달질(예: W+, Do, DdSo)을 확인해 주세요.");
        }
        String area = loc.group(1);
        c.location = area.startsWith("Dd") ? "Dd" : area.startsWith("D") ? "D" : "W";
        c.areaCode = area.equals(c.location) ? null : area;
        c.space = !loc.group(2).isEmpty();
        c.dq = loc.group(3);

        if (tokens.isEmpty()) {
            throw new CodeFormatException("결정인이 없습니다.");
        }
        String determinantsToken = tokens.removeFirst();
        if (!tokens.isEmpty() && Set.of("+", "o", "u", "-").contains(tokens.getFirst())) {
            determinantsToken += tokens.removeFirst();
        }
        c.parseDeterminants(determinantsToken);

        int i = 0;
        if (i < tokens.size() && (tokens.get(i).equals("(2)") || tokens.get(i).equals("2"))) {
            c.pair = true;
            i++;
        }
        while (i < tokens.size() && CONTENTS.contains(tokens.get(i))) {
            c.contents.add(tokens.get(i++));
        }
        if (c.contents.isEmpty()) {
            throw new CodeFormatException("반응내용(예: H, A, Bt)이 없습니다.");
        }
        if (i < tokens.size() && tokens.get(i).equals("P")) {
            c.popular = true;
            i++;
        }
        if (i < tokens.size() && Z.matcher(tokens.get(i)).matches()) {
            c.z = Double.parseDouble(tokens.get(i++));
            if (!Double.isFinite(c.z)) {
                throw new CodeFormatException("Z 점수를 확인해 주세요.");
            }
        }
        while (i < tokens.size()) {
            String t = SPECIAL_ALIAS.getOrDefault(tokens.get(i), tokens.get(i));
            i++;
            if (!SPECIALS.contains(t)) {
                throw new CodeFormatException("알 수 없는 기호입니다: " + t);
            }
            if (!c.specials.contains(t)) {
                c.specials.add(t);
            }
        }
        c.validateRequiredFields();
        return c;
    }

    private void parseDeterminants(String token) {
        String[] parts = token.split("\\.", -1);
        for (int k = 0; k < parts.length; k++) {
            String p = parts[k];
            boolean last = k == parts.length - 1;
            if (isDeterminant(p)) {
                determinants.add(p);
                continue;
            }
            // 마지막 결정인 뒤에 형태질이 붙는다(예: Mpo, FC-). 혼합반응에서는 각 결정인 뒤에 붙여 쓰기도 한다.
            String fqChar = p.isEmpty() ? "" : p.substring(p.length() - 1);
            String det = p.isEmpty() ? p : p.substring(0, p.length() - 1);
            if (Set.of("+", "o", "u", "-").contains(fqChar) && isDeterminant(det)) {
                determinants.add(det);
                if (last || "none".equals(fq)) {
                    fq = fqChar;
                }
                continue;
            }
            throw new CodeFormatException("결정인을 확인해 주세요: " + p);
        }
    }

    private void validateRequiredFields() {
        if (!LOCATIONS.contains(location) || !DQS.contains(dq)) {
            throw new CodeFormatException("반응영역과 발달질을 확인해 주세요.");
        }
        if (determinants.isEmpty()) {
            throw new CodeFormatException("결정인이 없습니다.");
        }
        Set<String> mayLackForm = Set.of("M", "m", "C", "Cn", "C'", "T", "V", "Y");
        for (String d : determinants) {
            String base = baseOf(d);
            if (!DETERMINANTS.contains(base)) {
                throw new CodeFormatException("결정인을 확인해 주세요: " + d);
            }
            if (MOVEMENT.contains(base) && activityOf(d) == null) {
                throw new CodeFormatException("운동 결정인에는 능동(a)·수동(p)을 붙여 주세요: " + d);
            }
        }
        boolean formRequired = determinants.stream().map(CodeLine::baseOf).anyMatch(b -> !mayLackForm.contains(b));
        if (formRequired && "none".equals(fq)) {
            throw new CodeFormatException("형태질(+, o, u, -)을 붙여 주세요.");
        }
    }

    /** AI 제안과 기존 호출은 기호 조합을 엄격히 검사한다. */
    public void validate() {
        validateRequiredFields();
        rejectWarnings(combinationWarnings());
    }

    private static void rejectWarnings(List<String> warnings) {
        if (!warnings.isEmpty()) {
            throw new CodeFormatException(warnings.getFirst());
        }
    }

    private List<String> combinationWarnings() {
        List<String> warnings = new ArrayList<>();
        Set<String> noForm = Set.of("C", "Cn", "C'", "T", "V", "Y");
        if (determinants.size() > 1 && determinants.contains("F")) {
            warnings.add("순수 형태(F)는 다른 결정인과 혼합하지 않습니다.");
        }
        // 같은 운동 결정인에 능동·수동이 함께 있으면 Ma.Mp가 아니라 Ma-p로 쓴다(워크북 61쪽)
        for (String m : List.of("M", "FM", "m")) {
            if (determinants.stream().filter(d -> baseOf(d).equals(m)).count() > 1) {
                warnings.add("같은 운동 결정인은 한 번만 씁니다. 능동과 수동이 함께면 " + m + "a-p로 적어 주세요.");
            }
        }
        // 반사 결정인을 쓰면 쌍반응을 기록하지 않는다(워크북 71쪽)
        if (pair && (hasDeterminant("Fr") || hasDeterminant("rF"))) {
            warnings.add("반사(Fr, rF)를 기호화하면 쌍반응 (2)는 적지 않습니다.");
        }
        boolean formless = determinants.stream().map(CodeLine::baseOf).allMatch(noForm::contains);
        if (formless && !"none".equals(fq)) {
            warnings.add("형태가 없는 결정인(C, C', T, V, Y, Cn)에는 형태질을 붙이지 않습니다.");
        }
        if ("+".equals(fq) && "v".equals(dq)) {
            warnings.add("발달질 v에는 형태질 +를 쓰지 않습니다.");
        }
        if (z != null && (z < 1.0 || z > 6.5)) {
            warnings.add("Z 점수는 1.0~6.5 사이여야 합니다.");
        }
        // Z 점수는 형태가 있는 반응에만 주고, 발달질 v에는 주지 않는다(워크북 92쪽)
        if (z != null && "none".equals(fq)) {
            warnings.add("형태가 없는 반응에는 Z 점수를 주지 않습니다.");
        }
        if (z != null && "v".equals(dq)) {
            warnings.add("발달질 v에는 Z 점수를 주지 않습니다.");
        }
        // W가 아니고 대상이 하나(o)이면 조직화가 없다. 흰 공간을 다른 영역과 합친 경우(ZS)만 예외(결정도 Z 1~3단계)
        if (z != null && !"W".equals(location) && "o".equals(dq) && !space) {
            warnings.add("W가 아닌 발달질 o 반응에는 Z 점수를 주지 않습니다(흰 공간을 함께 쓴 ZS만 예외).");
        }
        // 색채 명명(Cn)은 형태·대상과 연결 없이 색 이름만 말한 반응이라 다른 결정인과 섞지 않는다
        if (hasDeterminant("Cn") && determinants.size() > 1) {
            warnings.add("색채 명명(Cn)은 다른 결정인과 혼합하지 않습니다.");
        }
        // v가 아닌 W 반응은 형태가 있으면 언제나 ZW에 해당한다
        if (z == null && "W".equals(location) && !"v".equals(dq) && !"none".equals(fq)) {
            warnings.add("v가 아닌 W 반응에는 Z 점수(ZW)를 붙여 주세요.");
        }
        // AG, COP는 운동반응(M, FM, m)에만 채점한다(워크북 108쪽)
        boolean movement = MOVEMENT.stream().anyMatch(this::hasDeterminant);
        for (String s : List.of("AG", "COP")) {
            if (specials.contains(s) && !movement) {
                warnings.add(s + "는 운동 결정인(M, FM, m)이 있는 반응에만 붙입니다.");
            }
        }
        // CONTAM이면 같은 반응에 DV·DR·INCOM·FABCOM·ALOG를 더하지 않는다(워크북 113~114쪽)
        if (specials.contains("CONTAM") && specials.stream().anyMatch(s -> s.startsWith("DV") || s.startsWith("DR")
                || s.startsWith("INCOM") || s.startsWith("FABCOM") || s.equals("ALOG"))) {
            warnings.add("CONTAM이 있으면 DV·DR·INCOM·FABCOM·ALOG는 더하지 않습니다.");
        }
        // 색채 투사(CP)에는 유채색 결정인을 쓰지 않는다(워크북 113쪽)
        if (specials.contains("CP") && Set.of("FC", "CF", "C", "Cn").stream().anyMatch(this::hasDeterminant)) {
            warnings.add("색채 투사(CP)에는 유채색 결정인(FC, CF, C, Cn)을 쓰지 않습니다. 음영을 색으로 말했으면 FY·YF·Y로 적습니다.");
        }
        if (specials.contains("GHR") && specials.contains("PHR")) {
            warnings.add("GHR과 PHR은 함께 쓸 수 없습니다.");
        }
        for (String[] lv : new String[][] {{"DV1", "DV2"}, {"DR1", "DR2"}, {"INCOM1", "INCOM2"},
                {"FABCOM1", "FABCOM2"}}) {
            if (specials.contains(lv[0]) && specials.contains(lv[1])) {
                warnings.add(lv[0] + "과 " + lv[1] + "는 함께 쓸 수 없습니다.");
            }
        }
        return warnings;
    }

    /** 무채색 카드. 유채색 결정인(FC, CF, C, Cn)이 나올 수 없다. */
    public static final Set<String> ACHROMATIC_CARDS = Set.of("I", "IV", "V", "VI", "VII");
    private static final Set<String> HUMAN_CONTENTS = Set.of("H", "(H)", "Hd", "(Hd)", "Hx");
    private static final Set<String> COGNITIVE = Set.of("DV1", "DV2", "DR1", "DR2", "INCOM1", "INCOM2", "FABCOM1",
            "FABCOM2", "CONTAM", "ALOG");

    /** 카드를 알아야 하는 규칙까지 확인한다. 기호 조합 규칙({@link #validate()})을 먼저 확인한다. */
    public void validateFor(String card) {
        validateRequiredFields();
        rejectWarnings(ruleWarnings(card));
    }

    public List<String> ruleWarnings(String card) {
        List<String> warnings = combinationWarnings();
        if (ACHROMATIC_CARDS.contains(card)
                && Set.of("FC", "CF", "C", "Cn").stream().anyMatch(this::hasDeterminant)) {
            warnings.add("카드 " + card + "는 무채색 카드라 유채색 결정인(FC, CF, C, Cn)을 쓸 수 없습니다.");
        }
        String expected = expectedHumanCode(card);
        boolean hasG = specials.contains("GHR");
        boolean hasP = specials.contains("PHR");
        if (expected == null && (hasG || hasP)) {
            warnings.add("GHR·PHR은 인간표상 반응(인간 내용, M, COP·AG가 있는 FM)에만 붙입니다.");
        }
        if (expected != null && !specials.contains(expected)) {
            warnings.add("인간표상 반응이므로 " + expected + "를 붙여야 합니다(" + humanCodeReason(card) + ").");
        }
        return warnings;
    }

    /** 인간표상 반응인지(워크북 110쪽 세 가지 준거) */
    public boolean isHumanRepresentation() {
        return contents.stream().anyMatch(HUMAN_CONTENTS::contains) || hasDeterminant("M")
                || (hasDeterminant("FM") && (specials.contains("COP") || specials.contains("AG")));
    }

    /** 〈표 7-1〉의 단계를 차례로 적용해 GHR 또는 PHR을 정한다. 인간표상 반응이 아니면 null */
    public String expectedHumanCode(String card) {
        String reason = humanCodeReason(card);
        return reason == null ? null : reason.substring(0, 3);
    }

    private String humanCodeReason(String card) {
        if (!isHumanRepresentation()) {
            return null;
        }
        boolean goodForm = Set.of("+", "o", "u").contains(fq);
        boolean cognitiveExceptDv = specials.stream().anyMatch(s -> COGNITIVE.contains(s) && !s.startsWith("DV"));
        if (contents.contains("H") && goodForm && !cognitiveExceptDv && !specials.contains("AG")
                && !specials.contains("MOR")) {
            return "GHR, 1단계: 순수 인간반응, 형태질 +·o·u, DV 외 인지적 특수점수와 AG·MOR 없음";
        }
        boolean level2 = specials.stream().anyMatch(s -> s.endsWith("2"));
        if (!goodForm || specials.contains("ALOG") || specials.contains("CONTAM") || level2) {
            return "PHR, 2단계: 형태질 -·형태 없음, 또는 ALOG·CONTAM·수준 2 특수점수";
        }
        if (specials.contains("COP") && !specials.contains("AG")) {
            return "GHR, 3단계: AG 없는 COP";
        }
        if (specials.contains("FABCOM1") || specials.contains("MOR") || contents.contains("An")) {
            return "PHR, 4단계: FABCOM·MOR 또는 내용 An";
        }
        if (popular && Set.of("III", "IV", "VII", "IX").contains(card)) {
            return "GHR, 5단계: 카드 III·IV·VII·IX의 평범반응";
        }
        if (specials.contains("AG") || specials.contains("INCOM1") || specials.contains("DR1")
                || contents.contains("Hd")) {
            return "PHR, 6단계: AG·INCOM·DR 또는 내용 Hd";
        }
        return "GHR, 7단계: 그 외 인간표상 반응";
    }

    /** 부호 한 줄 문자열 */
    public String format() {
        StringBuilder sb = new StringBuilder();
        sb.append(areaCode == null ? location : areaCode).append(space ? "S" : "").append(dq).append(' ');
        sb.append(String.join(".", determinants));
        if (!"none".equals(fq)) {
            sb.append(fq);
        }
        if (pair) {
            sb.append(" (2)");
        }
        sb.append(' ').append(String.join(",", contents));
        if (popular) {
            sb.append(" P");
        }
        if (z != null) {
            sb.append(' ').append(String.format(Locale.ROOT, "%.1f", z));
        }
        for (String s : specials) {
            sb.append(' ').append(s);
        }
        return sb.toString();
    }

    public boolean hasDeterminant(String base) {
        return determinants.stream().anyMatch(d -> baseOf(d).equals(base));
    }

    public static class CodeFormatException extends RuntimeException {
        public CodeFormatException(String message) {
            super(message);
        }
    }
}

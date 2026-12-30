package com.inksight.score;

import java.util.Map;

import static com.inksight.score.FieldType.*;
import static java.util.Map.entry;

/**
 * 수정 가능한 섹션의 항목별 타입 정의. 중첩 Map 은 "부모.자식" 으로 등록한다.
 * 여기에 없는 섹션(location, fq, determinants, contents, approach, specialScores)은 수정하지 않는다.
 */
final class SummarySchema {

    private static final Map<String, Map<String, FieldType>> SECTIONS = Map.ofEntries(
        entry("core", Map.ofEntries(
            entry("R", INTEGER), entry("L", DOUBLE),
            entry("EB.left", INTEGER), entry("EB.right", DOUBLE),      // M : WSumC
            entry("EA", DOUBLE), entry("EBPer", DOUBLE_OR_NA),
            entry("eb.left", INTEGER), entry("eb.right", INTEGER),
            entry("es", INTEGER), entry("D", SIGNED_INTEGER),
            entry("Adj es", INTEGER), entry("Adj D", SIGNED_INTEGER),
            entry("FM", INTEGER), entry("m", INTEGER),
            entry("SumC'", INTEGER), entry("SumT", INTEGER),
            entry("SumV", INTEGER), entry("SumY", INTEGER))),
        entry("ideation", Map.ofEntries(
            entry("a:p.left", INTEGER), entry("a:p.right", INTEGER),
            entry("Ma:Mp.left", INTEGER), entry("Ma:Mp.right", INTEGER),
            entry("2AB+Art+Ay", INTEGER), entry("MOR", INTEGER),
            entry("Sum6", INTEGER), entry("Lv2", INTEGER), entry("WSum6", INTEGER),
            entry("M-", INTEGER), entry("Mnone", INTEGER))),
        entry("affect", Map.ofEntries(
            entry("FC:CF+C.left", INTEGER), entry("FC:CF+C.right", INTEGER),
            entry("Pure C", INTEGER),
            entry("SumC':WSumC.left", INTEGER), entry("SumC':WSumC.right", DOUBLE),
            entry("Afr", DOUBLE), entry("S", INTEGER),
            entry("Blends:R.left", INTEGER), entry("Blends:R.right", INTEGER),
            entry("CP", INTEGER))),
        entry("mediation", Map.ofEntries(
            entry("XA%", RATE), entry("WDA%", RATE), entry("X-%", RATE),
            entry("S-", INTEGER), entry("P", INTEGER),
            entry("X+%", RATE), entry("Xu%", RATE))),
        entry("processing", Map.ofEntries(
            entry("Zf", INTEGER), entry("W:D:Dd", RATIO3),
            entry("W:M.left", INTEGER), entry("W:M.right", INTEGER),
            entry("Zd", SIGNED_DOUBLE), entry("PSV", INTEGER),
            entry("DQ+", INTEGER), entry("DQv", INTEGER))),
        entry("interpersonal", Map.ofEntries(
            entry("COP", INTEGER), entry("AG", INTEGER),
            entry("a:p.left", INTEGER), entry("a:p.right", INTEGER),
            entry("Food", INTEGER), entry("SumT", INTEGER),
            entry("Human Cont", INTEGER), entry("Pure H", INTEGER),
            entry("PER", INTEGER), entry("Iso Index", DOUBLE),
            entry("GHR:PHR.left", INTEGER), entry("GHR:PHR.right", INTEGER))),
        entry("selfPerception", Map.ofEntries(
            entry("3r+(2)/R", DOUBLE), entry("Fr+rF", INTEGER), entry("SumV", INTEGER),
            entry("FD", INTEGER), entry("An+Xy", INTEGER), entry("MOR", INTEGER),
            entry("H:(H)+Hd+(Hd).left", INTEGER), entry("H:(H)+Hd+(Hd).right", INTEGER))),
        entry("specialIndices", Map.ofEntries(
            entry("PTI.score", INTEGER),   entry("PTI.positive", BOOLEAN),   entry("PTI.met", STRING_LIST),
            entry("DEPI.score", INTEGER),  entry("DEPI.positive", BOOLEAN),  entry("DEPI.met", STRING_LIST),
            entry("CDI.score", INTEGER),   entry("CDI.positive", BOOLEAN),   entry("CDI.met", STRING_LIST),
            entry("S-CON.score", INTEGER), entry("S-CON.positive", BOOLEAN), entry("S-CON.met", STRING_LIST),
            entry("HVI.positive", BOOLEAN), entry("HVI.met", STRING_LIST),
            entry("OBS.positive", BOOLEAN), entry("OBS.met", STRING_LIST)))
    );

    /** 오류 안내에 쓰는 화면의 이름. 화면에 없는 이름은 그대로 둔다 */
    private static final Map<String, String> LABELS = Map.ofEntries(
        entry("core", "핵심"), entry("ideation", "관념"), entry("affect", "정서"),
        entry("mediation", "중재"), entry("processing", "처리"), entry("interpersonal", "대인관계"),
        entry("selfPerception", "자기지각"), entry("specialIndices", "특수지표"),
        entry("left", "왼쪽 값"), entry("right", "오른쪽 값"));

    static String label(String name) {
        return LABELS.getOrDefault(name, name);
    }

    private SummarySchema() { }

    /** 사용자가 수정할 수 있는 섹션인지 */
    static boolean isEditable(String section) {
        return SECTIONS.containsKey(section);
    }

    /** 항목의 타입. 정의가 없으면 null */
    static FieldType typeOf(String section, String key) {
        return SECTIONS.getOrDefault(section, Map.of()).get(key);
    }

    /** 중첩 Map 안쪽 항목의 타입. 정의가 없으면 null */
    static FieldType typeOf(String section, String key, String subKey) {
        return typeOf(section, key + "." + subKey);
    }
}

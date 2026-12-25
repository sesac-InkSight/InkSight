package com.inksight.coding;

import com.inksight.refdata.ReferenceData;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 규칙 재확인(프로그램). 표로 정해지는 값(형태질, 평범반응, Z값)을 다시 확인해 AI 제안과 다르면 "규칙 불일치"로 표시한다.
 * Z 점수 숫자는 프로그램이 표로 채운다.
 */
@Component
public class RuleChecker {
    private final ReferenceData ref;
    private final LocationJudge judge;

    public RuleChecker(ReferenceData ref, LocationJudge judge) {
        this.ref = ref;
        this.judge = judge;
    }

    /**
     * @param zActivity AI가 고른 조직화 활동(ZW/ZA/ZD/ZS/null)
     * @param fqItem    AI 서버가 형태질 표에서 고른 항목(v4). 있으면 형태질은 이미 표 값이므로 글자 맞추기로 다시 보지 않는다
     * @param popularFromList P를 평범반응 목록으로 정했는지(v5). 그렇다면 글자 맞추기로 다시 보지 않는다
     * @return 규칙 불일치 목록. code의 z 값은 이 메서드가 채운다.
     */
    public List<String> check(String card, String response, String inquiry, List<String> areaCodes, CodeLine code,
                              String zActivity, String fqItem, boolean popularFromList) {
        List<String> issues = new ArrayList<>();
        String text = (response == null ? "" : response) + " " + (inquiry == null ? "" : inquiry);

        // 형태질: 표 A에서 영역 + 대상 이름으로 찾는다. 글자 맞추기는 부분 단어를 잘못 잡을 때가 많아(정답 세트 63%)
        // AI가 표 항목을 고르지 못했을 때만 참고로 쓴다
        TableHit hit = fqItem != null ? null
                : findFq(card, "W".equals(code.location) ? List.of("W") : areaCodes, text);
        if (hit != null) {
            String tableFq = hit.fq;
            String codeFq = "+".equals(code.fq) ? "o" : code.fq;
            if (!tableFq.equals(codeFq)) {
                issues.add("형태질: 표 A의 " + hit.area + " '" + hit.item + "'은 " + tableFq + " (제안 " + code.fq + ")");
            }
        }

        // 평범반응. 목록으로 정한 P(v5)는 영역과 대상을 이미 맞춰 본 값이다
        boolean expectedP = popularFromList ? code.popular : isPopular(card, code.location, areaCodes, text);
        if (expectedP != code.popular) {
            issues.add(expectedP ? "평범반응: 평범반응 목록과 일치하는데 P가 없습니다"
                                 : "평범반응: 평범반응 목록에서 찾지 못했습니다");
        }

        // Z 점수. 형태가 없는 반응, 발달질 v, 흰 공간 없이 W가 아닌 o에는 주지 않는다(CodeLine의 확인 규칙과 같다)
        code.z = null;
        boolean scorable = !"v".equals(code.dq) && !"none".equals(code.fq)
                && ("W".equals(code.location) || !"o".equals(code.dq) || code.space);
        // 형태가 있는 W 반응은 AI가 활동을 내지 않아도 ZW다
        if (zActivity == null && scorable && "W".equals(code.location)) {
            zActivity = "ZW";
        }
        if (zActivity != null) {
            // ZA·ZD는 분리된 대상이 관계를 맺을 때(발달질 + 또는 v/+), ZS는 흰 공간을 함께 쓸 때만
            if (("ZA".equals(zActivity) || "ZD".equals(zActivity)) && !"+".equals(code.dq) && !"v/+".equals(code.dq)) {
                issues.add("조직화: " + zActivity + "는 발달질 + 또는 v/+일 때만 줍니다(제안 " + code.dq + ")");
            }
            if ("ZS".equals(zActivity) && !code.space) {
                issues.add("조직화: ZS인데 흰 공간(S)을 쓰지 않았습니다");
            }
            if ("ZW".equals(zActivity) && !"W".equals(code.location)) {
                issues.add("조직화: ZW인데 반응영역이 W가 아닙니다");
            }
            if (("ZA".equals(zActivity) || "ZD".equals(zActivity)) && areaCodes.size() >= 2) {
                // 영역이 셋 이상이면 붙은 짝과 떨어진 짝이 섞일 수 있다. 맞는 짝이 하나도 없을 때만 알린다
                boolean anyAdjacent = false;
                boolean anyDistant = false;
                for (int i = 0; i < areaCodes.size(); i++) {
                    for (int j = i + 1; j < areaCodes.size(); j++) {
                        boolean adj = judge.adjacent(card, areaCodes.get(i), areaCodes.get(j));
                        anyAdjacent |= adj;
                        anyDistant |= !adj;
                    }
                }
                if ("ZA".equals(zActivity) && !anyAdjacent) {
                    issues.add("조직화: 표시한 영역이 서로 떨어져 있습니다(ZD 후보)");
                } else if ("ZD".equals(zActivity) && !anyDistant) {
                    issues.add("조직화: 표시한 영역이 서로 붙어 있습니다(ZA 후보)");
                }
            }
            if ("v".equals(code.dq)) {
                issues.add("조직화: 발달질 v에는 Z 점수를 주지 않습니다");
            }
            Double z = ref.zValue(card, switch (zActivity) {
                case "ZW" -> "W";
                case "ZA" -> "adjacent";
                case "ZD" -> "distant";
                case "ZS" -> "space";
                default -> "";
            });
            // W이면서 다른 조직화도 해당하면 더 큰 값을 준다
            if ("W".equals(code.location) && !"ZW".equals(zActivity)) {
                Double w = ref.zValue(card, "W");
                if (w != null && (z == null || w > z)) {
                    z = w;
                }
            }
            if (z == null && ref.has("card-tables.json")) {
                issues.add("조직화: 카드 " + card + "의 Z값을 표에서 찾지 못했습니다");
            }
            code.z = scorable ? z : null;
        }
        return issues;
    }

    /**
     * GHR/PHR은 〈표 7-1〉 단계로 정해지므로 프로그램이 붙인다. AI 제안과 다르면 불일치로 남긴다.
     * AI 서버는 GHR/PHR을 내지 않으므로(프롬프트에서 뺌) AI가 둘 다 안 냈으면 채우기만 하고 불일치로 보지 않는다.
     * 12-12 실제 흐름 시험에서 사람이 나오는 반응 14개 중 5개가 이 때문에 잘못 "규칙과 다름"으로 표시됐다.
     * @return 불일치 문구(없으면 null)
     */
    public String applyHumanCode(String card, CodeLine code) {
        String expected = code.expectedHumanCode(card);
        boolean hadG = code.specials.contains("GHR");
        boolean hadP = code.specials.contains("PHR");
        code.specials.removeIf(s -> s.equals("GHR") || s.equals("PHR"));
        if (expected != null) {
            code.specials.add(expected);
        }
        if (!hadG && !hadP) {
            return null;
        }
        boolean same = expected == null ? !hadG && !hadP
                : "GHR".equals(expected) ? hadG && !hadP : hadP && !hadG;
        if (same) {
            return null;
        }
        return "인간표상: 표 7-1 단계로는 " + (expected == null ? "GHR·PHR 없음" : expected) + "(제안과 달라 고쳐 둠)";
    }

    /** 카드별 표와 기호 조합에서 발견한 확정 전 경고. 입력 부호의 값은 바꾸지 않는다. */
    public List<String> confirmationWarnings(String card, CodeLine code) {
        List<String> warnings = code.ruleWarnings(card);
        JsonNode table = ref.get("card-tables.json").path(card);
        JsonNode areas = table.path("areaCodes").path(code.location);
        if (code.areaCode != null && !"Dd99".equals(code.areaCode) && areas.isArray() && !areas.isEmpty()) {
            // 영역표는 흰 영역을 DS5처럼 적고, 잉크 영역에 흰 공간을 함께 쓴 D3S는 D3으로 적혀 있다
            String white = code.space ? code.areaCode.replaceFirst("^(Dd|D)", "$1S") : code.areaCode;
            if (areas.valueStream().map(JsonNode::asString)
                    .noneMatch(area -> area.equals(code.areaCode) || area.equals(white))) {
                warnings.add("카드 " + card + "의 영역표에 " + white + "가 없습니다.");
            }
        }
        if (code.z == null) {
            return warnings;
        }
        JsonNode z = table.path("z");
        List<Double> allowed = new ArrayList<>();
        for (String k : List.of("W", "adjacent", "distant", "space")) {
            if (z.has(k)) {
                allowed.add(z.get(k).asDouble());
            }
        }
        if (!allowed.isEmpty() && allowed.stream().noneMatch(v -> Math.abs(v - code.z) < 1e-9)) {
            warnings.add("카드 " + card + "의 Z값은 ZW " + z.path("W").asDouble()
                    + ", ZA " + z.path("adjacent").asDouble() + ", ZD " + z.path("distant").asDouble()
                    + ", ZS " + z.path("space").asDouble() + " 가운데 하나여야 합니다.");
        }
        return warnings;
    }

    /**
     * AI 서버로 보낼 형태질 표 항목: 표시한 영역들의 표 A 항목 전부(o, u, -만). 같은 이름은 한 번만.
     * W이면 W 항목만. 흰 공간 후보이면 S가 붙은 영역(D3 → DS3, Dd23 → DdS23)도 함께 찾는다.
     * 평가(ai-server/eval/fq_table.py entries)와 같은 규칙이다.
     */
    public List<CodingAi.FqEntry> fqEntries(String card, String location, List<String> areaCodes, boolean space) {
        List<String> areas = new ArrayList<>();
        if ("W".equals(location)) {
            areas.add("W");
        } else {
            for (String a : areaCodes) {
                areas.add(a);
                if (space) {
                    areas.add(a.replaceFirst("^(Dd|D)", "$1S"));
                }
            }
        }
        JsonNode cardNode = ref.get("fq-table.json").path("cards").path(card);
        List<CodingAi.FqEntry> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String area : areas) {
            for (JsonNode e : rows(cardNode, area)) {
                String item = e.path("item").asString("").trim();
                String fq = e.path("fq").asString("-");
                // 방향 조건: v(거꾸로) 또는 < >(옆으로). 같은 이름이라도 방향이 다르면 따로 둔다
                String rot = e.path("v").asBoolean(false) ? "v"
                        : e.path("rot").asString("").isBlank() ? null : e.path("rot").asString("");
                if (!item.isEmpty() && List.of("o", "u", "-").contains(fq) && seen.add(item + "|" + rot)) {
                    out.add(new CodingAi.FqEntry(item, fq, rot));
                }
            }
        }
        return out;
    }

    /**
     * AI 서버로 보낼 평범반응 목록: 평범반응의 영역이 반응영역(W 등)이나 표시한 영역 번호 가운데 하나와 같은 것.
     * W 반응은 카드 전체를 썼으므로 그 카드의 평범반응을 모두 넣는다(예: 카드 VIII W 안의 D1 동물도 P).
     * 평가(ai-server/eval/fq_table.py populars)와 같은 규칙이다. AI 서버는 이 목록과 반응내용으로 P를 정한다.
     */
    public List<CodingAi.PopularEntry> popularEntries(String card, String location, List<String> areaCodes) {
        List<CodingAi.PopularEntry> out = new ArrayList<>();
        for (JsonNode p : ref.get("card-tables.json").path(card).path("populars")) {
            boolean areaOk = "W".equals(location);
            for (JsonNode a : p.path("areas")) {
                String code = a.asString("");
                if (code.equals(location) || areaCodes.contains(code)) {
                    areaOk = true;
                }
            }
            if (areaOk) {
                List<String> contents = new ArrayList<>();
                p.path("contents").forEach(c -> contents.add(c.asString("")));
                List<String> names = new ArrayList<>();
                if (p.path("nameRequired").asBoolean(false)) {
                    p.path("keywords").forEach(k -> names.add(k.asString("")));
                }
                out.add(new CodingAi.PopularEntry(p.path("description").asString(""), contents, names));
            }
        }
        return out;
    }

    /** 영역 하나의 표 항목. 표에는 "D3/DS3"처럼 두 영역을 한 제목으로 묶은 곳이 있다 */
    private static JsonNode rows(JsonNode cardNode, String area) {
        JsonNode entries = cardNode.path(area);
        if (entries.isMissingNode()) {
            for (Map.Entry<String, JsonNode> k : cardNode.properties()) {
                if (Arrays.asList(k.getKey().split("/")).contains(area)) {
                    return k.getValue();
                }
            }
        }
        return entries;
    }

    private TableHit findFq(String card, List<String> areas, String text) {
        JsonNode cardNode = ref.get("fq-table.json").path("cards").path(card);
        TableHit best = null;
        for (String area : areas) {
            // 표에는 "D3/DS3"처럼 두 영역을 한 제목으로 묶은 곳이 있다
            JsonNode entries = cardNode.path(area);
            if (entries.isMissingNode()) {
                for (Map.Entry<String, JsonNode> k : cardNode.properties()) {
                    if (Arrays.asList(k.getKey().split("/")).contains(area)) {
                        entries = k.getValue();
                    }
                }
            }
            for (JsonNode e : entries) {
                String item = e.path("item").asString("");
                String head = item.split("[(,，]")[0].trim();
                if (head.isEmpty() || !mentions(text, head)) {
                    continue;
                }
                if (best == null || head.length() > best.item.split("[(,，]")[0].trim().length()) {
                    best = new TableHit(area, item, e.path("fq").asString("-"));
                }
            }
        }
        return best;
    }

    private boolean isPopular(String card, String location, List<String> areaCodes, String text) {
        for (JsonNode p : ref.get("card-tables.json").path(card).path("populars")) {
            boolean areaOk = false;
            for (JsonNode a : p.path("areas")) {
                String code = a.asString("");
                if (code.equals(location) || areaCodes.contains(code)) {
                    areaOk = true;
                }
            }
            if (!areaOk) {
                continue;
            }
            for (JsonNode k : p.path("keywords")) {
                if (!k.asString("").isBlank() && text.contains(k.asString(""))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 한 글자 항목(새, 배 등)은 낱말로 쓰였을 때만(뒤에 조사 한 글자까지) 맞는 것으로 본다. */
    private static boolean mentions(String text, String head) {
        if (head.length() >= 2) {
            return text.contains(head);
        }
        for (String token : text.split("[\\s,.!?]+")) {
            if (token.startsWith(head) && token.length() <= 2) {
                return true;
            }
        }
        return false;
    }

    private record TableHit(String area, String item, String fq) {}
}

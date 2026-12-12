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
     * @return 규칙 불일치 목록. code의 z 값은 이 메서드가 채운다.
     */
    public List<String> check(String card, String response, String inquiry, List<String> areaCodes, CodeLine code,
                              String zActivity) {
        List<String> issues = new ArrayList<>();
        String text = (response == null ? "" : response) + " " + (inquiry == null ? "" : inquiry);

        // 형태질: 표 A에서 영역 + 대상 이름으로 찾는다
        TableHit hit = findFq(card, "W".equals(code.location) ? List.of("W") : areaCodes, text);
        if (hit != null) {
            String tableFq = hit.fq;
            String codeFq = "+".equals(code.fq) ? "o" : code.fq;
            if (!tableFq.equals(codeFq)) {
                issues.add("형태질: 표 A의 " + hit.area + " '" + hit.item + "'은 " + tableFq + " (제안 " + code.fq + ")");
            }
        }

        // 평범반응
        boolean expectedP = isPopular(card, code.location, areaCodes, text);
        if (expectedP != code.popular) {
            issues.add(expectedP ? "평범반응: 평범반응 목록과 일치하는데 P가 없습니다"
                                 : "평범반응: 평범반응 목록에서 찾지 못했습니다");
        }

        // Z 점수
        code.z = null;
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
                boolean adj = judge.adjacent(card, areaCodes.get(0), areaCodes.get(1));
                if ("ZA".equals(zActivity) && !adj) {
                    issues.add("조직화: 표시한 영역이 서로 떨어져 있습니다(ZD 후보)");
                } else if ("ZD".equals(zActivity) && adj) {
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
            if ("W".equals(code.location) && !"v".equals(code.dq) && !"ZW".equals(zActivity)) {
                Double w = ref.zValue(card, "W");
                if (w != null && (z == null || w > z)) {
                    z = w;
                }
            }
            if (z == null && ref.has("card-tables.json")) {
                issues.add("조직화: 카드 " + card + "의 Z값을 표에서 찾지 못했습니다");
            }
            code.z = z;
        }
        return issues;
    }

    /**
     * GHR/PHR은 〈표 7-1〉 단계로 정해지므로 프로그램이 붙인다. AI 제안과 다르면 불일치로 남긴다.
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
        boolean same = expected == null ? !hadG && !hadP
                : "GHR".equals(expected) ? hadG && !hadP : hadP && !hadG;
        if (same) {
            return null;
        }
        return "인간표상: 표 7-1 단계로는 " + (expected == null ? "GHR·PHR 없음" : expected) + "(제안과 달라 고쳐 둠)";
    }

    /** 입력한 Z 점수가 그 카드의 Z값(ZW, ZA, ZD, ZS) 가운데 하나인지 확인한다. 표가 없으면 넘어간다. */
    public void checkZValue(String card, CodeLine code) {
        if (code.z == null || !ref.has("card-tables.json")) {
            return;
        }
        JsonNode z = ref.get("card-tables.json").path(card).path("z");
        List<Double> allowed = new ArrayList<>();
        for (String k : List.of("W", "adjacent", "distant", "space")) {
            if (z.has(k)) {
                allowed.add(z.get(k).asDouble());
            }
        }
        if (!allowed.isEmpty() && allowed.stream().noneMatch(v -> Math.abs(v - code.z) < 1e-9)) {
            throw new CodeLine.CodeFormatException("카드 " + card + "의 Z값은 ZW " + z.path("W").asDouble()
                    + ", ZA " + z.path("adjacent").asDouble() + ", ZD " + z.path("distant").asDouble()
                    + ", ZS " + z.path("space").asDouble() + " 가운데 하나여야 합니다.");
        }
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

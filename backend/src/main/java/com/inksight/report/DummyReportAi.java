package com.inksight.report;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 더미 보고서 초안. 실제 모델 없이 몇 가지 수치로 정해진 문장을 이어 붙인다.
 * 문장은 팀이 직접 쓴 것이며 해석서 문장을 옮기지 않았다. 흐름 시험용이다.
 */
@Component
// 보고서 AI는 부호 AI와 따로 켠다(inksight.ai.report-provider). 보고서 담당이 AI 서버를 연결하기 전까지 더미
@ConditionalOnProperty(prefix = "inksight.ai", name = "report-provider", havingValue = "dummy", matchIfMissing = true)
public class DummyReportAi implements ReportAi {

    @Override
    public Draft draft(long examId, Map<String, Object> s) {
        List<String> sentences = new ArrayList<>();
        Map<String, String> basis = new LinkedHashMap<>();

        Double r = num(s.get("R"));
        Double lambda = num(s.get("L"));
        if (r != null && lambda != null) {
            basis.put("R / L", fmt(r) + " / " + fmt(lambda));
            if (r < 14) {
                sentences.add("전체 반응 수(R " + fmt(r) + ")가 적어 아래 수치의 해석에는 조심이 필요합니다.");
            }
            if (lambda > 0.99) {
                sentences.add("형태만 보고 답한 반응의 비율(L " + fmt(lambda)
                        + ")이 높아, 복잡한 상황을 단순하게 받아들이고 처리하려는 경향이 시사됩니다.");
            } else if (lambda < 0.3) {
                sentences.add("형태만 보고 답한 반응의 비율(L " + fmt(lambda)
                        + ")이 낮아, 자극의 여러 측면에 많이 반응하는 편일 가능성이 있습니다.");
            }
        }
        Double xa = num(s.get("XA%"));
        Double wda = num(s.get("WDA%"));
        Double xminus = num(s.get("X-%"));
        Double xplus = num(s.get("X+%"));
        if (xa != null && wda != null) {
            basis.put("XA% / WDA%", fmt2(xa) + " / " + fmt2(wda));
        }
        if (xplus != null && xminus != null) {
            basis.put("X+% / X-%", fmt2(xplus) + " / " + fmt2(xminus));
            if (xminus >= 0.2) {
                sentences.add("형태가 맞지 않는 반응(X-% " + fmt2(xminus)
                        + ")이 일부 나타나 상황을 자기 방식대로 해석할 가능성이 있습니다.");
            }
            if (xplus < 0.55) {
                sentences.add("흔하고 관습적인 방식으로 본 반응(X+% " + fmt2(xplus) + ")이 적은 편입니다.");
            }
        }
        Object fc = s.get("FC:CF+C");
        if (fc != null) {
            basis.put("FC:CF+C", String.valueOf(fc));
            sentences.add("색채 반응의 비율(FC:CF+C " + fc + ")로 볼 때 정서 표현의 조절 방식은 면담에서 함께 확인하는 것이 좋겠습니다.");
        }
        Object cdi = s.get("CDI");
        if (cdi != null) {
            basis.put("CDI", String.valueOf(cdi));
            if (String.valueOf(cdi).contains("YES") || String.valueOf(cdi).contains("해당")) {
                sentences.add("대처 결함 지표(CDI)가 해당되어 일상의 대인관계 상황에서 어려움을 겪을 가능성이 있습니다.");
            }
        }
        Double cop = num(s.get("COP"));
        Double pureH = num(s.get("Pure H"));
        if (cop != null && pureH != null) {
            basis.put("COP / Pure H", fmt(cop) + " / " + fmt(pureH));
            if (cop == 0 && pureH == 0) {
                sentences.add("협력 반응(COP)과 온전한 사람 반응(Pure H)이 나타나지 않아 타인에 대한 관심과 기대를 추가로 확인할 필요가 있습니다.");
            }
        }
        if (sentences.isEmpty()) {
            sentences.add("구조적 요약에서 두드러지게 벗어난 수치는 보이지 않습니다.");
        }
        sentences.add("이상의 소견은 가설이며 다른 검사 결과와 임상 면담을 종합하여 판단해야 합니다.");
        return new Draft(
                String.join(" ", sentences),
                basis,
                "dummy",
                null
        );
    }

    private static Double num(Object o) {
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        if (o == null) {
            return null;
        }
        try {
            return Double.parseDouble(String.valueOf(o));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.format("%.2f", d);
    }

    private static String fmt2(double d) {
        return String.format("%.2f", d).replaceFirst("^0", "");
    }

    @Override
    public String modelName() {
        return "dummy";
    }
}

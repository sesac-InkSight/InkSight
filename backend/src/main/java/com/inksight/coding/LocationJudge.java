package com.inksight.coding;

import com.inksight.exam.ExamDocument;
import com.inksight.refdata.ReferenceData;
import com.inksight.refdata.ReferenceData.Area;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 반응영역 판정(프로그램). 임상심리사가 그린 동그라미(타원)와 카드 영역 지도(다각형)의 겹침으로 W/D/Dd를 정한다.
 *
 * <p>기준값은 기획서상 "미정"이라 임시값을 쓴다. 정답지로 시험한 뒤 조정한다.</p>
 */
@Component
public class LocationJudge {
    /**
     * 동그라미의 이 비율 이상이 한 D 영역 안에 있으면 그 영역을 본 것으로 본다
     */
    static final double INSIDE_MIN = 0.55;
    /**
     * 두 번째로 많이 겹친 영역도 이 비율 이상이면 "확인 필요"
     */
    static final double AMBIGUOUS_SECOND = 0.30;
    /**
     * 동그라미가 D 영역의 이 비율보다 작게 덮으면 그 영역의 일부(Dd)로 본다
     */
    static final double COVER_MIN_FOR_D = 0.25;
    /**
     * 흰 영역(S)과 이 비율 이상 겹치면 S 후보
     */
    static final double SPACE_MIN = 0.20;

    private static final int GRID = 48;

    private final ReferenceData ref;

    public LocationJudge(ReferenceData ref) {
        this.ref = ref;
    }

    private static boolean inside(Area a, double x, double y) {
        for (List<double[]> poly : a.polygons()) {
            if (pointInPolygon(poly, x, y)) {
                return true;
            }
        }
        return false;
    }

    static boolean pointInPolygon(List<double[]> poly, double x, double y) {
        boolean in = false;
        for (int i = 0, j = poly.size() - 1; i < poly.size(); j = i++) {
            double[] pi = poly.get(i);
            double[] pj = poly.get(j);
            if ((pi[1] > y) != (pj[1] > y) && x < (pj[0] - pi[0]) * (y - pi[1]) / (pj[1] - pi[1]) + pi[0]) {
                in = !in;
            }
        }
        return in;
    }

    static double polygonArea(List<double[]> poly) {
        double s = 0;
        for (int i = 0, j = poly.size() - 1; i < poly.size(); j = i++) {
            s += (poly.get(j)[0] + poly.get(i)[0]) * (poly.get(j)[1] - poly.get(i)[1]);
        }
        return Math.abs(s / 2);
    }

    public Result judge(String card, boolean wholeW, List<ExamDocument.Mark> marks) {
        List<Area> areas = ref.areas(card);
        Set<String> codes = new LinkedHashSet<>();
        boolean space = false;
        boolean uncertain = false;
        List<String> notes = new ArrayList<>();
        String location;

        if (marks.isEmpty() && !wholeW) {
            return new Result(null, List.of(), false, true, List.of("위치 표시가 없습니다."));
        }
        if (areas.isEmpty() && !wholeW) {
            return new Result(null, List.of(), false, true, List.of("카드 영역 지도가 없어 반응영역을 정하지 못했습니다."));
        }

        boolean anyDd = false;
        for (ExamDocument.Mark mark : marks) {
            List<Overlap> overlaps = new ArrayList<>();
            for (Area a : areas) {
                Overlap o = overlap(mark, a);
                if ("S".equals(a.kind())) {
                    if (o.insideRatio >= SPACE_MIN) {
                        space = true;
                    }
                    continue;
                }
                overlaps.add(o);
            }
            // 큰 영역이 작은 영역을 포함하는 경우가 있어(예: 카드 I D2 ⊃ D7) 겹침 비율(IoU)이 가장 큰 영역을 고른다
            Overlap best = overlaps.stream().filter(o -> o.insideRatio >= INSIDE_MIN)
                    .max(Comparator.comparingDouble(x -> x.iou)).orElse(null);
            if (best != null) {
                codes.add(best.area.code());
                if ("Dd".equals(best.area.kind()) || best.coverRatio < COVER_MIN_FOR_D) {
                    anyDd = true;
                    notes.add(mark.getOrder() + "번 표시: " + best.area.code() + "의 작은 일부(Dd 후보)");
                }
                continue;
            }
            List<Overlap> partial = overlaps.stream().filter(o -> o.insideRatio >= AMBIGUOUS_SECOND)
                    .sorted((x, y) -> Double.compare(y.insideRatio, x.insideRatio)).toList();
            if (partial.size() >= 2) {
                uncertain = true;
                codes.add(partial.get(0).area.code());
                notes.add(mark.getOrder() + "번 표시: " + partial.get(0).area.code() + "와 "
                        + partial.get(1).area.code() + "에 걸쳐 있음");
            } else if (partial.size() == 1) {
                uncertain = true;
                codes.add(partial.getFirst().area.code());
                notes.add(mark.getOrder() + "번 표시: " + partial.getFirst().area.code() + " 경계에 걸쳐 있음");
            } else {
                anyDd = true;
                notes.add(mark.getOrder() + "번 표시: 번호가 붙은 D 영역 밖(Dd 후보)");
            }
        }

        if (wholeW) {
            location = "W";
            // 위치 표시 없이 W만 골랐으면 흰 공간을 썼는지 그림으로 알 수 없다. S 여부는 반응·질문 단계 말로 정한다
            if (marks.isEmpty()) {
                space = true;
            }
        } else if (uncertain) location = null;
        else {
            location = anyDd ? "Dd" : "D";
        }
        return new Result(location, new ArrayList<>(codes), space, location == null, notes);
    }

    /**
     * 두 영역이 서로 붙어 있는지(영역 지도의 인접 정보)
     */
    public boolean adjacent(String card, String a, String b) {
        for (Area area : ref.areas(card)) {
            if (area.code().equals(a) && area.adjacent().contains(b)) {
                return true;
            }
            if (area.code().equals(b) && area.adjacent().contains(a)) {
                return true;
            }
        }
        return false;
    }

    private Overlap overlap(ExamDocument.Mark m, Area a) {
        int inEllipse = 0;
        int inBoth = 0;
        double rx = Math.max(m.getRadiusX(), 0.005);
        double ry = Math.max(m.getRadiusY(), 0.005);
        for (int i = 0; i < GRID; i++) {
            for (int j = 0; j < GRID; j++) {
                double x = m.getCenterX() - rx + (2 * rx) * (i + 0.5) / GRID;
                double y = m.getCenterY() - ry + (2 * ry) * (j + 0.5) / GRID;
                double dx = (x - m.getCenterX()) / rx;
                double dy = (y - m.getCenterY()) / ry;
                if (dx * dx + dy * dy > 1) {
                    continue;
                }
                inEllipse++;
                if (inside(a, x, y)) {
                    inBoth++;
                }
            }
        }
        double ellipseArea = Math.PI * rx * ry;
        double intersect = inEllipse == 0 ? 0 : ellipseArea * inBoth / inEllipse;
        double areaSize = 0;
        for (List<double[]> poly : a.polygons()) {
            areaSize += polygonArea(poly);
        }
        double union = ellipseArea + areaSize - intersect;
        return new Overlap(a, inEllipse == 0 ? 0 : (double) inBoth / inEllipse,
                areaSize == 0 ? 0 : Math.min(1, intersect / areaSize), union <= 0 ? 0 : intersect / union);
    }

    private record Overlap(Area area, double insideRatio, double coverRatio, double iou) {
    }

    public record Result(String location, List<String> areaCodes, boolean spaceCandidate, boolean uncertain,
                         List<String> notes) {
    }
}

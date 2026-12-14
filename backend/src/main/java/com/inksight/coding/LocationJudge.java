package com.inksight.coding;

import com.inksight.exam.ExamDocument;
import com.inksight.refdata.ReferenceData;
import com.inksight.refdata.ReferenceData.Area;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 반응영역 판정(프로그램). 임상심리사가 그린 동그라미(타원)와 카드 영역 지도(다각형)의 겹침으로 W/D/Dd를 정한다.
 *
 * <p>12-12 바꿈: 동그라미는 잉크 둘레를 넉넉하게 감싸므로 흰 바탕이 많이 들어간다. 그래서 동그라미 전체가 아니라
 * "동그라미가 덮은 잉크"(영역 지도에 있는 D·Dd 영역의 합)만 센다. 영역마다
 * 덮은 잉크 ÷ (덮은 잉크 + 그 영역에서 덮지 않은 잉크) 점수를 내어 가장 높은 영역을 고른다.
 * 덮은 잉크를 가장 많이 설명하면서 덮지 않고 남긴 잉크가 가장 적은 영역이다(예: 카드 III에서 사람 하나만 감싸면
 * 아래 가운데까지 포함하는 D1보다 D9가 높다). 좌우 대칭으로 두 조각인 영역은 동그라미가 닿은 조각만 그 영역으로 본다.
 * 판정을 포기하지 않는다. 점수가 비슷한 다른 후보가 있으면 메모로만 남긴다.</p>
 *
 * <p>기준값은 기획서상 "미정"이라 임시값을 쓴다. 정답지로 시험한 뒤 조정한다.</p>
 */
@Component
public class LocationJudge {
    /**
     * 두 번째 후보의 점수가 1등의 이 비율 이상이면 "비슷한 후보"로 메모한다(판정은 1등으로 한다)
     */
    static final double CLOSE_SECOND = 0.85;
    /**
     * 표시들이 고른 D 영역들이 큰 D 영역을 이 비율 이상 채우면 그 큰 영역으로 묶는다
     */
    static final double COMPOUND_MIN = 0.85;
    /**
     * 동그라미가 D 영역의 이 비율보다 작게 덮으면 그 영역의 일부(Dd)로 본다
     */
    static final double COVER_MIN_FOR_D = 0.25;
    /**
     * 흰 영역(S)과 이 비율 이상 겹치면 S 후보
     */
    static final double SPACE_MIN = 0.20;
    /**
     * [전체(W)]를 누르지 않았어도 표시들이 반점 잉크의 이 비율 이상을 덮으면 W로 본다(동그라미는 둘레가 정확하지 않다)
     */
    static final double WHOLE_MIN = 0.93;
    /**
     * 표시가 고른 영역 하나가 반점 잉크의 이 비율 이상이면(예: 카드 IV D7) 넉넉한 동그라미로 W와 가를 수 없어, W로 정하되 그 영역일 수 있다고 메모한다
     */
    static final double BIG_AREA_SHARE = 0.85;
    /**
     * 표시가 잉크 영역에 이 점수 이상 맞으면 흰 영역(S)을 반응영역으로 고르지 않는다
     */
    static final double INK_FIT = 0.30;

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

        if (wholeW) {
            return judgeWhole(areas, marks);
        }
        List<Area> inkAreas = areas.stream().filter(a -> !"S".equals(a.kind())).toList();
        List<Area> spaceAreas = areas.stream().filter(a -> "S".equals(a.kind())).toList();
        List<Picked> picked = new ArrayList<>();
        for (ExamDocument.Mark mark : marks) {
            Overlap bestSpace = null;
            for (Area a : spaceAreas) {
                // 흰 영역(S)은 그전처럼 동그라미 전체 대비 겹침으로 본다. S 여부는 반응·질문 단계 말로 AI가 정한다
                Overlap o = overlap(mark, a);
                if (o.insideRatio >= SPACE_MIN) {
                    space = true;
                    if (bestSpace == null || o.iou > bestSpace.iou) {
                        bestSpace = o;
                    }
                }
            }
            List<Score> scores = score(mark, inkAreas, spaceAreas);
            // 12-13: 표시가 잉크보다 흰 영역(DS5, DdS26 등)에 더 많이 놓이면 그 흰 영역을 반응영역으로 본다
            // (예: 카드 II 가운데 흰 부분을 로켓으로 본 반응은 DS5). 흰 영역 번호가 DS면 D, DdS면 Dd
            // 흰 영역 지도는 잉크 일부를 품기도 해서(예: 카드 IX DS8 안의 D8) 잉크 영역에 잘 맞는 표시는 잉크 영역으로 둔다
            boolean fitsInk = !scores.isEmpty() && scores.getFirst().score >= INK_FIT;
            if (bestSpace != null && bestSpace.insideRatio >= 0.7 && !fitsInk
                    && bestSpace.insideRatio > inkFraction(mark, inkAreas, spaceAreas)) {
                Area sa = bestSpace.area;
                boolean dd = sa.code().startsWith("Dd");
                picked.add(new Picked(sa, dd, null));
                notes.add(mark.getOrder() + "번 표시: 흰 공간 " + sa.code() + "을 짚음");
                continue;
            }
            if (scores.isEmpty()) {
                notes.add(mark.getOrder() + "번 표시: 잉크가 없는 곳(흰 바탕)에 그려짐");
                continue;
            }
            Score best = scores.getFirst();
            boolean dd = "Dd".equals(best.area.kind()) || best.cover < COVER_MIN_FOR_D;
            String note = null;
            if (dd && !"Dd".equals(best.area.kind())) {
                note = mark.getOrder() + "번 표시: " + best.area.code() + "의 작은 일부(Dd 후보)";
            }
            // 1등을 통째로 품는 큰 영역(점수가 같음)은 후보로 적지 않는다
            if (scores.size() >= 2 && scores.get(1).score >= best.score * CLOSE_SECOND
                    && Math.abs(scores.get(1).score - best.score) >= 0.005) {
                notes.add(mark.getOrder() + "번 표시: " + best.area.code() + "로 판정, 비슷한 후보 "
                        + scores.get(1).area.code());
            }
            picked.add(new Picked(best.area, dd, note));
        }
        // 한 반응의 표시들이 큰 영역과 그 안의 작은 영역을 함께 고르면(예: 카드 III 사람 D9 + 그 다리 D5)
        // 작은 쪽은 큰 영역의 일부로 보고 접는다. 큰 영역을 고른 표시가 그 영역을 D로 본 경우에만 접는다
        List<Picked> kept = new ArrayList<>();
        for (Picked p : picked) {
            // 같은 영역을 한 표시는 통째로, 다른 표시는 작게 짚었으면(예: 카드 I 바닷가재 D4 전체 + 그 안의 눈) 작은 쪽을 접는다
            boolean folded = picked.stream().anyMatch(o -> o != p && !o.dd
                    && (o.area == p.area ? p.dd : contained(p.area, o.area)));
            if (!folded) {
                kept.add(p);
            }
        }
        kept = mergeIntoCompound(kept, inkAreas, notes);
        List<String> plainD = kept.stream().filter(p -> !p.dd).map(p -> p.area.code()).distinct().toList();
        if (plainD.size() >= 2) {
            // 12-13: 번호 붙은 합친 영역이 없는 D 조합. 정답 세트에서 대상이 여럿이면 D(중심 대상 번호),
            // 한 대상이 여러 영역에 걸치면 Dd99였다(예: 카드 III 피가 D2와 D3에 걸침 → Ddv99). 표시만으로는 가를 수 없다
            notes.add(String.join(", ", plainD) + "을 함께 짚었고 이 조합에는 번호가 없음. 대상이 여럿이면 D, "
                    + "대상 하나가 여러 영역에 걸치면 Dd99");
        }
        boolean anyDd = false;
        for (Picked p : kept) {
            codes.add(p.area.code());
            anyDd |= p.dd;
            if (p.note != null) {
                notes.add(p.note);
            }
        }
        boolean anyInk = !picked.isEmpty();
        // 모든 표시가 흰 바탕에만 있을 때만 영역을 정하지 못한다
        uncertain = !anyInk;

        if (uncertain) {
            location = null;
        } else {
            location = anyDd ? "Dd" : "D";
        }
        // 12-13: [전체(W)]를 누르지 않았어도 표시들이 반점 잉크를 거의 다 덮으면 W
        double whole = inkCoverage(marks, inkAreas, spaceAreas);
        if (whole >= WHOLE_MIN) {
            List<String> wNotes = new ArrayList<>();
            wNotes.add("표시가 반점 잉크의 " + Math.round(whole * 100) + "%를 덮어 전체(W)로 판정. "
                    + "반점의 일부를 빼고 말했다면 고쳐 주세요");
            // 반점 대부분을 차지하는 D 영역(예: 카드 IV D7)은 넉넉한 동그라미로는 W와 가를 수 없다
            kept.stream().filter(p -> !"S".equals(p.area.kind()))
                    .filter(p -> areaInkShare(p.area, inkAreas, spaceAreas) >= BIG_AREA_SHARE)
                    .findFirst()
                    .ifPresent(p -> wNotes.add(p.area.code() + "(반점의 대부분)만 썼다면 " + p.area.code() + "로 고쳐 주세요"));
            return new Result("W", List.of(), space, false, wNotes);
        }
        return new Result(location, new ArrayList<>(codes), space, location == null, notes);
    }

    /**
     * [전체(W)]: 반응영역은 W. 함께 그린 표시는 내담자가 짚은 부분(예: 눈, 입)이라 영역을 바꾸지 않고
     * 흰 공간(S)을 짚었는지만 본다. 표시가 없으면 흰 공간을 썼는지 그림으로 알 수 없어 S 후보로 두고, 말로 정한다.
     */
    private Result judgeWhole(List<Area> areas, List<ExamDocument.Mark> marks) {
        if (marks.isEmpty()) {
            return new Result("W", List.of(), true, false, List.of());
        }
        boolean space = false;
        List<String> notes = new ArrayList<>();
        for (ExamDocument.Mark mark : marks) {
            for (Area a : areas) {
                if ("S".equals(a.kind()) && overlap(mark, a).insideRatio >= SPACE_MIN) {
                    space = true;
                    notes.add("전체(W) 안에서 " + mark.getOrder() + "번 표시가 흰 공간 " + a.code() + "을 짚음");
                }
            }
        }
        if (!space) {
            notes.add("전체(W) 안에서 짚은 부분 " + marks.size() + "곳 모두 흰 공간이 아님");
        }
        return new Result("W", List.of(), space, false, notes);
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

    private static boolean inAny(List<Area> list, double x, double y) {
        for (Area a : list) {
            if (inside(a, x, y)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isInk(List<Area> inkAreas, List<Area> spaceAreas, double x, double y) {
        return inAny(inkAreas, x, y) && !inAny(spaceAreas, x, y);
    }

    /** 동그라미 넓이 중 잉크(흰 영역 제외)가 차지하는 비율 */
    private static double inkFraction(ExamDocument.Mark m, List<Area> inkAreas, List<Area> spaceAreas) {
        double rx = Math.max(m.getRadiusX(), 0.005);
        double ry = Math.max(m.getRadiusY(), 0.005);
        int in = 0;
        int ink = 0;
        for (int i = 0; i < GRID; i++) {
            for (int j = 0; j < GRID; j++) {
                double x = m.getCenterX() - rx + (2 * rx) * (i + 0.5) / GRID;
                double y = m.getCenterY() - ry + (2 * ry) * (j + 0.5) / GRID;
                double dx = (x - m.getCenterX()) / rx;
                double dy = (y - m.getCenterY()) / ry;
                if (dx * dx + dy * dy > 1) {
                    continue;
                }
                in++;
                if (isInk(inkAreas, spaceAreas, x, y)) {
                    ink++;
                }
            }
        }
        return in == 0 ? 0 : (double) ink / in;
    }

    /** 반점 잉크 전체 중 영역 하나가 차지하는 비율 */
    static double areaInkShare(Area area, List<Area> inkAreas, List<Area> spaceAreas) {
        int n = 120;
        int ink = 0;
        int in = 0;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                double x = (i + 0.5) / n;
                double y = (j + 0.5) / n;
                if (!isInk(inkAreas, spaceAreas, x, y)) {
                    continue;
                }
                ink++;
                if (inside(area, x, y)) {
                    in++;
                }
            }
        }
        return ink == 0 ? 0 : (double) in / ink;
    }

    /** 반점 잉크 전체(영역 지도의 D·Dd 합, 흰 영역 제외) 중 표시들이 덮은 비율. 카드 전체를 격자 점으로 잰다 */
    static double inkCoverage(List<ExamDocument.Mark> marks, List<Area> inkAreas, List<Area> spaceAreas) {
        int n = 120;
        int ink = 0;
        int covered = 0;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                double x = (i + 0.5) / n;
                double y = (j + 0.5) / n;
                if (!isInk(inkAreas, spaceAreas, x, y)) {
                    continue;
                }
                ink++;
                for (ExamDocument.Mark m : marks) {
                    double rx = Math.max(m.getRadiusX(), 0.005);
                    double ry = Math.max(m.getRadiusY(), 0.005);
                    double dx = (x - m.getCenterX()) / rx;
                    double dy = (y - m.getCenterY()) / ry;
                    if (dx * dx + dy * dy <= 1) {
                        covered++;
                        break;
                    }
                }
            }
        }
        return ink == 0 ? 0 : (double) covered / ink;
    }

    /**
     * 표시 하나로 잉크 영역(D·Dd)마다 점수를 내어 높은 순으로 돌려준다. 동그라미가 잉크를 덮지 않으면 빈 목록.
     *
     * <p>잉크 = 영역 지도에 있는 D·Dd 영역의 합. 동그라미 안 흰 바탕은 세지 않는다.
     * 영역의 크기는 동그라미가 닿은 조각(다각형)만 더한다. 좌우 두 조각인 영역을 한쪽만 짚어도 그 영역으로 보기 위해서다.</p>
     */
    private List<Score> score(ExamDocument.Mark m, List<Area> inkAreas, List<Area> spaceAreas) {
        double rx = Math.max(m.getRadiusX(), 0.005);
        double ry = Math.max(m.getRadiusY(), 0.005);
        int inEllipse = 0;
        int ink = 0;
        int[] hit = new int[inkAreas.size()];
        List<boolean[]> touched = new ArrayList<>();
        for (Area a : inkAreas) {
            touched.add(new boolean[a.polygons().size()]);
        }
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
                boolean onInk = false;
                for (int k = 0; k < inkAreas.size(); k++) {
                    List<List<double[]>> polys = inkAreas.get(k).polygons();
                    boolean inArea = false;
                    for (int p = 0; p < polys.size(); p++) {
                        if (pointInPolygon(polys.get(p), x, y)) {
                            touched.get(k)[p] = true;
                            inArea = true;
                        }
                    }
                    if (inArea) {
                        hit[k]++;
                        onInk = true;
                    }
                }
                if (onInk) {
                    ink++;
                }
            }
        }
        if (inEllipse == 0 || ink == 0) {
            return List.of();
        }
        double cell = Math.PI * rx * ry / inEllipse; // 표본 점 하나가 나타내는 넓이
        double inkArea = ink * cell;
        List<Score> out = new ArrayList<>();
        for (int k = 0; k < inkAreas.size(); k++) {
            if (hit[k] == 0) {
                continue;
            }
            Area a = inkAreas.get(k);
            double size = 0;
            for (int p = 0; p < a.polygons().size(); p++) {
                if (touched.get(k)[p]) {
                    size += polygonArea(a.polygons().get(p));
                }
            }
            double inter = Math.min(hit[k] * cell, size);
            double union = inkArea + size - inter;
            double total = 0;
            for (List<double[]> poly : a.polygons()) {
                total += polygonArea(poly);
            }
            out.add(new Score(a, union <= 0 ? 0 : inter / union, size <= 0 ? 0 : inter / size, total));
        }
        // 점수가 같으면(닿은 조각이 같으면) 전체가 작은 영역을 고른다. 큰 영역이 작은 영역을 품는 경우
        // (예: 카드 III D1 = D9 + 아래 가운데) 표시가 큰 영역의 나머지 조각에 닿지 않았다면 작은 영역이 더 맞다
        // 넓이까지 거의 같으면(같은 모양을 조각만 달리 나눈 영역, 예: 카드 VI D1과 좌우로 나눈 D4) 조각이 적은 쪽,
        // 동그라미 하나로 통째 짚은 영역을 고른다
        out.sort((s1, s2) -> {
            if (Math.abs(s1.score - s2.score) >= 0.005) {
                return Double.compare(s2.score, s1.score);
            }
            if (Math.abs(s1.total - s2.total) < 0.02 * Math.max(s1.total, s2.total)) {
                return Integer.compare(s1.area.polygons().size(), s2.area.polygons().size());
            }
            return Double.compare(s1.total, s2.total);
        });
        return out;
    }

    /**
     * score: 덮은 잉크 ÷ (표시가 덮은 잉크 전체 + 영역에서 덮지 않은 잉크), cover: 영역(닿은 조각)을 덮은 비율,
     * total: 영역 전체(모든 조각) 넓이
     */
    private record Score(Area area, double score, double cover, double total) {
    }

    private record Picked(Area area, boolean dd, String note) {
    }

    /**
     * 한 반응의 표시들이 고른 D 영역들이 모두 한 큰 D 영역 안에 있고 합쳐서 그 영역을 거의 다(85% 이상) 채우면
     * 그 큰 영역 하나로 묶는다(예: 카드 VIII D6 = D2+D4+D5+D7+D8, 카드 X D10 = D4+D5). 후보가 여럿이면 가장 작은 영역.
     * 큰 영역에 들어가지 않는 영역이 하나라도 있으면(예: VIII D1 동물 + D2 산) 묶지 않는다.
     */
    private static List<Picked> mergeIntoCompound(List<Picked> kept, List<Area> inkAreas, List<String> notes) {
        if (kept.size() < 2 || kept.stream().anyMatch(p -> p.dd)) {
            return kept;
        }
        List<Area> parts = kept.stream().map(Picked::area).distinct().toList();
        if (parts.size() < 2) {
            return kept;
        }
        Area best = null;
        double bestSize = Double.MAX_VALUE;
        for (Area big : inkAreas) {
            if (!"D".equals(big.kind()) || parts.contains(big)) {
                continue;
            }
            if (parts.stream().allMatch(p -> contained(p, big)) && coverage(big, parts) >= COMPOUND_MIN) {
                double size = 0;
                for (List<double[]> poly : big.polygons()) {
                    size += polygonArea(poly);
                }
                if (size < bestSize) {
                    best = big;
                    bestSize = size;
                }
            }
        }
        if (best == null) {
            return kept;
        }
        notes.add(String.join("+", parts.stream().map(Area::code).toList()) + "를 합친 영역 " + best.code() + "로 묶음");
        return List.of(new Picked(best, false, null));
    }

    /**
     * 영역(big)의 몇 %가 다른 영역들(parts) 중 하나 안에 있는지. big 조각마다 격자 점으로 잰다
     */
    private static double coverage(Area big, List<Area> parts) {
        int total = 0;
        int in = 0;
        for (List<double[]> poly : big.polygons()) {
            double minX = 1, minY = 1, maxX = 0, maxY = 0;
            for (double[] p : poly) {
                minX = Math.min(minX, p[0]);
                maxX = Math.max(maxX, p[0]);
                minY = Math.min(minY, p[1]);
                maxY = Math.max(maxY, p[1]);
            }
            for (int i = 0; i < 32; i++) {
                for (int j = 0; j < 32; j++) {
                    double x = minX + (maxX - minX) * (i + 0.5) / 32;
                    double y = minY + (maxY - minY) * (j + 0.5) / 32;
                    if (!pointInPolygon(poly, x, y)) {
                        continue;
                    }
                    total++;
                    final double fx = x, fy = y;
                    if (parts.stream().anyMatch(a -> inside(a, fx, fy))) {
                        in++;
                    }
                }
            }
        }
        return total == 0 ? 0 : (double) in / total;
    }

    /**
     * 작은 영역(inner)이 거의 다(90% 이상) 큰 영역(outer) 안에 있는지. inner 조각마다 격자 점으로 잰다
     */
    private static boolean contained(Area inner, Area outer) {
        int total = 0;
        int in = 0;
        for (List<double[]> poly : inner.polygons()) {
            double minX = 1, minY = 1, maxX = 0, maxY = 0;
            for (double[] p : poly) {
                minX = Math.min(minX, p[0]);
                maxX = Math.max(maxX, p[0]);
                minY = Math.min(minY, p[1]);
                maxY = Math.max(maxY, p[1]);
            }
            for (int i = 0; i < 24; i++) {
                for (int j = 0; j < 24; j++) {
                    double x = minX + (maxX - minX) * (i + 0.5) / 24;
                    double y = minY + (maxY - minY) * (j + 0.5) / 24;
                    if (!pointInPolygon(poly, x, y)) {
                        continue;
                    }
                    total++;
                    if (inside(outer, x, y)) {
                        in++;
                    }
                }
            }
        }
        return total > 0 && in >= total * 0.9;
    }

    public record Result(String location, List<String> areaCodes, boolean spaceCandidate, boolean uncertain,
                         List<String> notes) {
    }
}

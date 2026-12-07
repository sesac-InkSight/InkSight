package com.inksight.refdata;

import com.inksight.common.AppProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * 저작권 자료(워크북에서 옮긴 표)를 비공개 폴더(private-data)에서 읽는다.
 * 파일이 없으면 해당 기능은 "자료 없음"으로 동작한다(규칙 재확인 생략, 요약표 일부 계산 생략).
 *
 * <ul>
 *   <li>fq-table.json: 표 A 형태질 목록</li>
 *   <li>card-tables.json: 카드별 Z값, 평범반응, 영역 번호</li>
 *   <li>area-map.json: 카드별 영역 다각형(대략)</li>
 *   <li>score-tables.json: Zest, D 점수 변환표, 특수지표 기준 등</li>
 * </ul>
 */
@Component
public class ReferenceData {
    private static final Logger log = LoggerFactory.getLogger(ReferenceData.class);

    private final Path dir;
    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final Map<String, JsonNode> cache = new LinkedHashMap<>();

    public ReferenceData(AppProperties props) {
        this.dir = Path.of(props.privateDataPath()).toAbsolutePath().normalize();
        log.info("비공개 자료 폴더: {}", dir);
    }

    public synchronized JsonNode get(String fileName) {
        return cache.computeIfAbsent(fileName, this::load);
    }

    public synchronized void reload() {
        cache.clear();
    }

    public boolean has(String fileName) {
        JsonNode n = get(fileName);
        return n != null && !n.isMissingNode() && !n.isNull();
    }

    private JsonNode load(String fileName) {
        Path p = dir.resolve(fileName);
        if (!Files.exists(p)) {
            log.warn("비공개 자료 없음: {}", p);
            return mapper.missingNode();
        }
        try {
            return mapper.readTree(Files.readString(p));
        } catch (Exception e) {
            log.error("비공개 자료를 읽지 못했습니다: {}", p, e);
            return mapper.missingNode();
        }
    }

    public Map<String, Boolean> status() {
        Map<String, Boolean> m = new LinkedHashMap<>();
        for (String f : List.of("fq-table.json", "card-tables.json", "area-map.json", "score-tables.json")) {
            m.put(f, has(f));
        }
        return m;
    }

    /** 카드의 Z값. kind: W, adjacent, distant, space */
    public Double zValue(String card, String kind) {
        JsonNode z = get("card-tables.json").path(card).path("z").path(kind);
        return z.isNumber() ? z.asDouble() : null;
    }

    /** 카드의 영역 다각형 목록 */
    public List<Area> areas(String card) {
        List<Area> list = new ArrayList<>();
        for (JsonNode a : get("area-map.json").path("cards").path(card).path("areas")) {
            List<List<double[]>> polys = new ArrayList<>();
            for (JsonNode poly : a.path("polygons")) {
                List<double[]> pts = new ArrayList<>();
                for (JsonNode pt : poly) {
                    pts.add(new double[] {pt.get(0).asDouble(), pt.get(1).asDouble()});
                }
                if (pts.size() >= 3) {
                    polys.add(pts);
                }
            }
            List<String> adj = new ArrayList<>();
            a.path("adjacent").forEach(n -> adj.add(n.asString()));
            list.add(new Area(a.path("code").asString(), a.path("kind").asString("D"), polys, adj));
        }
        return list;
    }

    public record Area(String code, String kind, List<List<double[]>> polygons, List<String> adjacent) {}
}

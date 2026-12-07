package com.inksight.hospital;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 임시 병원 목록(resources/data/hospitals.json, 100곳). 외부 병원 API를 연결하기 전까지 쓴다. */
@Component
public class StaticHospitalDirectory implements HospitalDirectory {
    private final List<Hospital> hospitals = new ArrayList<>();

    public StaticHospitalDirectory() throws IOException {
        try (InputStream in = new ClassPathResource("data/hospitals.json").getInputStream()) {
            JsonNode root = JsonMapper.builder().build().readTree(in);
            for (JsonNode h : root) {
                hospitals.add(new Hospital(h.path("name").asString(), h.path("region").asString()));
            }
        }
    }

    @Override
    public List<Hospital> search(String query, int limit) {
        String q = query == null ? "" : query.replace(" ", "");
        return hospitals.stream()
                .filter(h -> q.isEmpty() || h.name().replace(" ", "").contains(q) || h.region().contains(q))
                .limit(limit)
                .toList();
    }

    @Override
    public boolean contains(String name) {
        return hospitals.stream().anyMatch(h -> h.name().equals(name));
    }
}

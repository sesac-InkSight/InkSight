package com.inksight.hospital;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 문의 작성 화면의 소속 병원 고르기 */
@RestController
public class HospitalController {
    private final HospitalDirectory hospitals;

    public HospitalController(HospitalDirectory hospitals) {
        this.hospitals = hospitals;
    }

    @GetMapping("/api/hospitals")
    public List<HospitalDirectory.Hospital> search(@RequestParam(defaultValue = "") String q,
                                                   @RequestParam(defaultValue = "100") int limit) {
        return hospitals.search(q.trim(), Math.min(Math.max(1, limit), 100));
    }
}

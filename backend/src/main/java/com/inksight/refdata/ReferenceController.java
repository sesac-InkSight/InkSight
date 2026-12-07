package com.inksight.refdata;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/reference")
public class ReferenceController {
    private final ReferenceData data;

    public ReferenceController(ReferenceData data) {
        this.data = data;
    }

    /** 비공개 자료 파일이 준비되었는지 */
    @GetMapping("/status")
    public Map<String, Boolean> status() {
        return data.status();
    }

    @PostMapping("/reload")
    public Map<String, Boolean> reload() {
        data.reload();
        return data.status();
    }
}

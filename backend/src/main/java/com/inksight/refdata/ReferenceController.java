package com.inksight.refdata;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ReferenceController {
    private final ReferenceData data;

    public ReferenceController(ReferenceData data) {
        this.data = data;
    }

    /** 비공개 자료 파일이 준비되었는지 */
    @GetMapping("/api/reference/status")
    public Map<String, Boolean> status() {
        return data.status();
    }

    /** 자료 파일을 다시 읽는다. 읽을 때마다 비공개 파일을 열어서 관리자만 부를 수 있다(/api/admin/**) */
    @PostMapping("/api/admin/reference/reload")
    public Map<String, Boolean> reload() {
        data.reload();
        return data.status();
    }
}

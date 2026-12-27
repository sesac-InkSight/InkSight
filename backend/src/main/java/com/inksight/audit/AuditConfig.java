package com.inksight.audit;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 내담자 검사 기록과 그 파생 자료(사진, AI 정확도 기록)를 다루는 경로에 감사 기록을 건다. */
@Configuration
public class AuditConfig implements WebMvcConfigurer {
    private final AuditLog audit;
    private final ExamInterceptor examInterceptor;

    public AuditConfig(AuditLog audit, ExamInterceptor examInterceptor) {
        this.audit = audit;
        this.examInterceptor = examInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AuditInterceptor(audit))
            .addPathPatterns("/api/exams", "/api/exams/**", "/api/record", "/api/record/**", "/api/analysis",
                "/api/ocr", "/api/ocr/**", "/api/admin/ai/**", "/api/admin/audit", "/api/trash", "/api/trash/**")
            .order(1);
        registry.addInterceptor(examInterceptor)
                .addPathPatterns("/api/exams", "/api/exams/**", "/api/analysis", "/api/record", "/api/record/**")
                .order(2);
    }
}

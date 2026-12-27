package com.inksight.ocr;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 검사가 없어질 때(삭제·탈퇴) 사진 읽기 작업과 사진 파일을 지운다. OcrService는 ExamService를 쓰므로, 거꾸로 부를 수 있게 따로 둔다. */
@Component
public class OcrImages {
    private static final Logger log = LoggerFactory.getLogger(OcrImages.class);
    private final OcrJobRepository jobs;

    public OcrImages(OcrJobRepository jobs) {
        this.jobs = jobs;
    }

    /** DB에서 검사를 지우기 전에 불러야 한다(지우면 경로를 알 수 없다). 파일은 커밋된 뒤에 지운다. */
    public void deleteAfterCommit(long examId) {
        List<String> paths = jobs.findImagePaths(examId);
        jobs.deleteByExam(examId);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (String path : paths) {
                    try {
                        Files.deleteIfExists(Path.of(path));
                    } catch (IOException e) {
                        log.warn("검사 {}의 사진 파일을 지우지 못했습니다", examId); // 남은 파일은 24시간 정리가 지운다
                    }
                }
            }
        });
    }
}

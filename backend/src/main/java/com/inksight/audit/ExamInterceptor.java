package com.inksight.audit;

import com.inksight.admin.CurrentUser;
import com.inksight.common.ApiException;
import com.inksight.exam.ExamFile;
import com.inksight.exam.ExamFileRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Map;
import java.util.stream.Stream;

/** 검사에 관련된 로직을 실행할 때, 해당 exam 의 소유권을 사용자가 가지고 있을 때만 접근 가능 */
@Component
public class ExamInterceptor  implements HandlerInterceptor {

    private final CurrentUser currentUser;
    private final ExamFileRepository examRepository;

    public ExamInterceptor(CurrentUser currentUser, ExamFileRepository examRepository) {
        this.currentUser = currentUser;
        this.examRepository = examRepository;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        var vars = (Map<String, String>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);

        // request 에서 examId 를 가져온다.
        String raw = null;
        if(vars != null) {
            raw = Stream.of(vars.get("examId"), vars.get("id"), request.getParameter("examId"))
                .filter(StringUtils::hasText)
                .findFirst()
                .orElse(null);
        }
        // examId가 없는 경로는 넘겨준다.
        if (raw == null) {
            return true;
        }
        long examId;
        try {
            examId = Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("검사 번호가 올바르지 않습니다.");
        }
        ExamFile exam = examRepository.findById(examId).orElse(null);
        if(exam == null) {
            throw ApiException.notFound("해당 검사가 존재하지 않습니다.");
        }

        // 현재 로그인한 유저
        Long userId = currentUser.id();
        // 로그인 정보가 없는 유저는 거절한다.
        if(userId == null) {
//            return false;
            throw ApiException.unAuthorized("사용자의 로그인 정보가 없습니다.");
        }

        // examId 가 있을 경우 해당 소유권을 가졌는지 확인
        exam = examRepository.findByIdAndUserId(examId, userId);
        if(exam == null) {
            throw ApiException.forbidden("해당 검사에 접근할 권한이 없습니다.");
        }

        return true;
    }
}

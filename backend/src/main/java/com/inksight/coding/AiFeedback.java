package com.inksight.coding;

import com.inksight.common.CryptoConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 부호 정확도 기록(테이블 정의서 AI_FEEDBACK + 부호 추천 Agent 4-2의 칸). 반응 하나를 확정할 때마다 한 줄.
 *
 * <ul>
 *   <li>검사·반응은 외래키로 묶지 않고 값만 보관한다. 검사를 지워도 정확도 기록은 남는다.</li>
 *   <li>[다시 고치기] 뒤 다시 확정하면 같은 반응이 여러 줄이 된다. 집계할 때는 반응마다 마지막 줄만 센다.</li>
 *   <li>가린 원문은 few-shot·정답 세트 후보다. 암호화해서 저장한다.</li>
 * </ul>
 */
@Entity
@Table(name = "ai_feedback", indexes = {
        @Index(name = "idx_ai_feedback_coding", columnList = "coding_id"),
        @Index(name = "idx_ai_feedback_created", columnList = "created_at")})
@Getter
@Setter
@NoArgsConstructor
public class AiFeedback {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "feedback_id")
    private Long id;

    @Column(name = "exam_id", nullable = false)
    private Long examId;

    /** EXAM_CODING.coding_id. 검사가 지워지면 없을 수도 있다 */
    @Column(name = "coding_id")
    private Long codingId;

    /** 확정한 임상심리사 */
    @Column(name = "user_id")
    private Long userId;

    @Column(name = "card_no", nullable = false)
    private int cardNo;

    @Column(name = "response_no", nullable = false)
    private int responseNo;

    /** 확정 부호(사용자가 고친 값 포함) */
    @Column(nullable = false, length = 255)
    private String code;

    /** AI 초안 부호(고치기 전 그대로). AI 제안이 없었으면 비어 있다 */
    @Column(name = "ai_code", length = 255)
    private String aiCode;

    @Column(name = "rule_issues", nullable = false)
    private int ruleIssues;

    /** 규칙 불일치 내용 JSON 배열 */
    @Column(name = "rule_issue_list", columnDefinition = "TEXT")
    private String ruleIssueList;

    /** AI가 "확인 필요"로 표시한 칸 이름 JSON 배열. 이 표시가 없던 때 분석한 반응은 비어 있다 */
    @Column(name = "uncertain_fields", columnDefinition = "TEXT")
    private String uncertainFields;

    @Column(name = "ai_model", length = 60)
    private String aiModel;

    @Column(name = "prompt_version", length = 45)
    private String promptVersion;

    /** AI 확신도 0~1 */
    private Double confidence;

    /** 부호를 고쳐서 확정했는지(ai_code와 code가 다름) */
    @Column(name = "is_modified", nullable = false)
    private boolean modified;

    @Convert(converter = CryptoConverter.class)
    @Column(name = "response_masked", columnDefinition = "TEXT")
    private String responseMasked;

    @Convert(converter = CryptoConverter.class)
    @Column(name = "reason_masked", columnDefinition = "TEXT")
    private String reasonMasked;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now().withNano(0);

    /** 통계 조회용(AiFeedbackRepository.latestSlim): 가린 원문·규칙 불일치 내용은 채우지 않는다 */
    public AiFeedback(Long id, Long examId, Long codingId, Long userId, int cardNo, int responseNo, String code,
                      String aiCode, int ruleIssues, String aiModel, String promptVersion, Double confidence,
                      boolean modified, LocalDateTime createdAt) {
        this.id = id;
        this.examId = examId;
        this.codingId = codingId;
        this.userId = userId;
        this.cardNo = cardNo;
        this.responseNo = responseNo;
        this.code = code;
        this.aiCode = aiCode;
        this.ruleIssues = ruleIssues;
        this.aiModel = aiModel;
        this.promptVersion = promptVersion;
        this.confidence = confidence;
        this.modified = modified;
        this.createdAt = createdAt;
    }
}

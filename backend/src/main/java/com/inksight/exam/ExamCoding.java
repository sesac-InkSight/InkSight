package com.inksight.exam;

import com.inksight.common.CryptoConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/**
 * 검사지/부호화(테이블 정의서의 EXAM_CODING). 반응 하나가 한 행이다.
 * 위쪽은 검사 기록, 아래쪽은 부호화 결과다. confirmed가 null이면 아직 분석하지 않은 반응이다.
 */
@Entity
@Table(name = "exam_coding")
@Getter
@Setter
@NoArgsConstructor
public class ExamCoding {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "coding_id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "exam_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private ExamFile exam;

    /** 카드 번호 1~10 (I~X) */
    @Column(name = "card_no", nullable = false)
    private int cardNo;

    @Column(name = "response_no", nullable = false)
    private int responseNo;

    /** 암호화해서 저장한다(CryptoConverter). 글자 수 제한(200자)은 서비스에서 평문으로 검사한다. */
    @Convert(converter = CryptoConverter.class)
    @Column(nullable = false, columnDefinition = "TEXT")
    private String response = "";

    /** 질문 단계 답변 */
    @Convert(converter = CryptoConverter.class)
    @Column(columnDefinition = "TEXT")
    private String reason;

    /** 선택 영역(선택 순서대로) JSON 배열 */
    @Convert(converter = CryptoConverter.class)
    @Column(columnDefinition = "TEXT")
    private String area;

    @Column(name = "is_wide")
    private boolean wide;

    /** 카드 방향: null(바로 봄), "<", ">", "v"(거꾸로) */
    @Column(length = 2)
    private String rotation;

    // ───── 부호화 결과 ─────

    /** 현재 부호(임상심리사가 고친 값 포함) */
    @Column(length = 255)
    private String code;

    /** AI가 제안한 부호(고치기 전 그대로) */
    @Column(name = "ai_code", length = 255)
    private String aiCode;

    private Double confidence;

    @Convert(converter = CryptoConverter.class)
    @Column(columnDefinition = "TEXT")
    private String evidence;

    /** 임상심리사가 확정했는지. null = 아직 분석하지 않음 */
    private Boolean confirmed;

    @Column(length = 20)
    private String status;

    /** 규칙 불일치 내용 JSON 배열. 반응 글이 섞일 수 있어 암호화한다 */
    @Convert(converter = CryptoConverter.class)
    @Column(name = "rule_issue_list", columnDefinition = "TEXT")
    private String ruleIssueList;

    /** AI가 확인이 필요하다고 본 칸 이름 JSON 배열 */
    @Column(name = "uncertain_fields", columnDefinition = "TEXT")
    private String uncertainFields;

    /** 확인 필요 칸의 대안 값 JSON 배열 */
    @Column(columnDefinition = "TEXT")
    private String alternatives;

    /** 프로그램이 판정한 반응영역 */
    @Column(length = 10)
    private String location;

    /** 영역 번호 JSON 배열 */
    @Column(name = "area_codes", columnDefinition = "TEXT")
    private String areaCodes;

    @Column(name = "space_candidate")
    private Boolean spaceCandidate;

    @Column(name = "location_uncertain")
    private Boolean locationUncertain;

    @Column(name = "ai_model", length = 60)
    private String aiModel;

    @Column(name = "prompt_version", length = 45)
    private String promptVersion;

    /** 실명 등을 가린 반응·질문 단계 */
    @Convert(converter = CryptoConverter.class)
    @Column(name = "response_masked", columnDefinition = "TEXT")
    private String responseMasked;

    @Convert(converter = CryptoConverter.class)
    @Column(name = "reason_masked", columnDefinition = "TEXT")
    private String reasonMasked;
}

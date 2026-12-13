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
import jakarta.persistence.Lob;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/**
 * 검사지/부호화(테이블 정의서의 EXAM_CODING). 반응 하나가 한 행이다.
 * 지금은 기록 화면 자동 저장에 필요한 칸만 두었다(부호·AI 제안 칸은 부호화 단계를 옮길 때 추가).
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
    @Lob
    @Column(nullable = false, columnDefinition = "TEXT")
    private String response = "";

    /** 질문 단계 답변 */
    @Convert(converter = CryptoConverter.class)
    @Lob
    @Column(columnDefinition = "TEXT")
    private String reason;

    /** 선택 영역(선택 순서대로) JSON 배열 */
    @Convert(converter = CryptoConverter.class)
    @Lob
    @Column(columnDefinition = "TEXT")
    private String area;

    @Column(name = "is_wide")
    private boolean wide;

    /** 카드 방향: null(바로 봄), "<", ">", "v"(거꾸로) */
    @Column(length = 2)
    private String rotation;
}

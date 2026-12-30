package com.inksight.score;

import com.inksight.exam.ExamFile;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/** 구조적 요약표 데이터를 저장하는 테이블 */
@Entity
@Table(name = "exam_summary")
@Getter
@Setter
@NoArgsConstructor
public class ExamSummary {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "summary_id")
    private Long id;
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "exam_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private ExamFile exam;
    /** 반응영역 */
    @Column(name = "location", nullable = false, columnDefinition = "TEXT")
    private String location;
    /** 형태질 */
    @Column(name = "fq", nullable = false, columnDefinition = "TEXT")
    private String fq;
    /** 결정인 */
    @Column(name = "determinants", nullable = false, columnDefinition = "TEXT")
    private String determinants;
    /** 반응내용 */
    @Column(name = "contents", nullable = false, columnDefinition = "TEXT")
    private String contents;
    /** 접근방식 */
    @Column(name = "approach", nullable = false, columnDefinition = "TEXT")
    private String approach;
    /** 특수점수 */
    @Column(name = "special_scores", nullable = false, columnDefinition = "TEXT")
    private String specialScores;
    /** 핵심 */
    @Column(name = "core", nullable = false, columnDefinition = "TEXT")
    private String core;
    /** 관념화 */
    @Column(name = "ideation", nullable = false, columnDefinition = "TEXT")
    private String ideation;
    /** 정서 */
    @Column(name = "affect", nullable = false, columnDefinition = "TEXT")
    private String affect;
    /** 중재 */
    @Column(name = "mediation", nullable = false, columnDefinition = "TEXT")
    private String mediation;
    /** 처리 */
    @Column(name = "processing", nullable = false, columnDefinition = "TEXT")
    private String processing;
    /** 대인관계 */
    @Column(name = "interpersonal", nullable = false, columnDefinition = "TEXT")
    private String interpersonal;
    /** 자기지각 */
    @Column(name = "self_perception", nullable = false, columnDefinition = "TEXT")
    private String selfPerception;
    /** 특수지표 */
    @Column(name = "special_indices", nullable = false, columnDefinition = "TEXT")
    private String specialIndices;
    /** 요약표 관련 노트 */
    @Column(name = "note", columnDefinition = "TEXT")
    private String note;

    /** 칼럼 한꺼번에 변경 */
    public void update(String location, String fq, String determinants, String contents, String approach, String specialScores, String core, String ideation, String affect, String mediation, String processing, String interpersonal, String selfPerception, String specialIndices, String note) {
        this.location = location;
        this.fq = fq;
        this.determinants = determinants;
        this.contents = contents;
        this.approach = approach;
        this.specialScores = specialScores;
        this.core = core;
        this.ideation = ideation;
        this.affect = affect;
        this.mediation = mediation;
        this.processing = processing;
        this.interpersonal = interpersonal;
        this.selfPerception = selfPerception;
        this.specialIndices = specialIndices;
        this.note = note;
    }
}

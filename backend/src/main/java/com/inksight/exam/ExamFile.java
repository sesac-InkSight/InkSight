package com.inksight.exam;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.type.SqlTypes;

/**
 * 검사 파일 메타데이터(테이블 정의서의 EXAM). 반응과 부호는 exam_coding에, 보고서는 검사 JSON 파일에 있고,
 * 여기에는 목록 조회와 상태 관리에 필요한 값만 둔다.
 */
@Entity
@Table(name = "exam")
@SQLRestriction("deleted_at is null") // 휴지통의 검사는 모든 조회에서 빠진다. 휴지통은 ExamFileRepository의 native 쿼리로만 본다
@Getter
@Setter
@NoArgsConstructor
public class ExamFile {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "exam_id")
    private Long id;

    /** 담당 임상심리사(user.user_id). 만든 사람을 저장한다. 계정을 찾을 수 없으면 비어 있다 */
    @Column(name = "user_id")
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Long userId;

    @Column(name = "client_code", nullable = false, length = 45)
    private String clientCode;

    @Column(name = "client_name", length = 45)
    private String clientName;

    @Column(name = "exam_date", nullable = false)
    private LocalDate examDate;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private ExamState state = ExamState.WRITING;

    @Column(name = "file_name", length = 200)
    private String fileName;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    /** 검사 기록(반응)이 바뀔 때마다 늘어나는 번호. 화면이 받은 번호와 같을 때만 저장해 두 탭의 덮어쓰기를 막는다 */
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    /** 휴지통으로 옮긴 때. 지우지 않았으면 null. 다른 저장이 덮어써 지운 검사가 되살아나지 않게 native 쿼리로만 바꾼다 */
    @Column(name = "deleted_at", insertable = false, updatable = false)
    private LocalDateTime deletedAt;

    @PrePersist
    void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}

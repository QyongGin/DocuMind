package com.documind.documind.domain.document.check;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;

/**
 * 검사 한 번(#345): 고른 항목을 범위(문서, 묶음, 전체)에서 센 기록.
 */
@Entity
@Table(name = "check_runs")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CheckRun {

    /** 검사 범위. */
    public enum Scope {
        DOCUMENT, GROUP, ALL
    }

    /** 검사 상태. */
    public enum Status {
        RUNNING, DONE, FAILED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Scope scope;

    // 문서 번호 글자나 묶음 이름. 전체 범위면 null
    @Column(length = 200)
    private String target;

    // 고른 항목 이름 배열
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "JSON")
    private String itemsJson;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "JSON")
    private String resultJson;

    // 검사를 요청한 관리자(users.id)
    @Column(nullable = false)
    private Long createdBy;

    @Column(nullable = false, updatable = false, columnDefinition = "datetime(6)")
    private LocalDateTime createdAt;

    @Column(columnDefinition = "datetime(6)")
    private LocalDateTime finishedAt;

    /**
     * 검사를 시작한다.
     *
     * @param scope     범위
     * @param target    문서 번호 글자나 묶음 이름. 전체면 null
     * @param itemsJson 고른 항목 이름 배열 JSON
     * @param createdBy 요청한 관리자(users.id)
     * @return 저장할 검사
     */
    public static CheckRun start(Scope scope, String target, String itemsJson, Long createdBy) {
        CheckRun run = new CheckRun();
        run.scope = scope;
        run.target = target;
        run.itemsJson = itemsJson;
        run.createdBy = createdBy;
        run.status = Status.RUNNING;
        return run;
    }

    /**
     * 결과를 남기고 끝낸다.
     *
     * @param resultJson 결과 JSON
     */
    public void finish(String resultJson) {
        this.resultJson = resultJson;
        this.status = Status.DONE;
        this.finishedAt = LocalDateTime.now();
    }

    /**
     * 실패로 끝낸다.
     */
    public void fail() {
        this.status = Status.FAILED;
        this.finishedAt = LocalDateTime.now();
    }

    // 저장 때 만든 시각을 남긴다
    @PrePersist
    void onCreate() {
        this.createdAt = LocalDateTime.now();
    }
}

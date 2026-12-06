package com.documind.documind.domain.document.change;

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
 * 반영 하나(#345): 검토 승인, 묶음 작업, 되돌리기 등이 DB와 색인을 바꾼 기록. 문서별 전후 값은 {@link DocumentChangeItem}에 있다.
 *
 * <p>다른 표는 id 값으로만 가리킨다(연관 매핑 없음). FK는 DB가 지킨다.</p>
 */
@Entity
@Table(name = "document_changes")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DocumentChange {

    private static final int MAX_ERROR_LENGTH = 500;

    /** 반영 종류. */
    public enum Kind {
        REVIEW, MOVE, MERGE, SPLIT, PRIMARY, YEAR, REVERT, INDEX_SYNC, IMPORT
    }

    /** 반영 상태. */
    public enum Status {
        /** 색인에 넣는 중. */
        APPLYING,
        /** DB와 색인 모두 반영됨. */
        APPLIED,
        /** 실패해서 DB와 색인 모두 전으로 돌림. */
        FAILED,
        /** 돌리기도 실패해 DB와 색인이 어긋난 채 남음. */
        MISMATCH,
        /** 뒤 반영이 되돌림. */
        REVERTED
    }

    /** 서버가 고른 반영 방법. */
    public enum Method {
        /** 색인 메타데이터만 고침. */
        METADATA,
        /** 지우고 다시 색인. */
        REINDEX,
        /** 둘이 섞임. */
        MIXED,
        /** 색인과 무관한 칸만 바뀜. */
        DB_ONLY
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private Kind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Method method;

    // 받은 요청 본문
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "JSON")
    private String requestJson;

    // 반영 때 센 미리 보기
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "JSON")
    private String previewJson;

    // 화면에 보여도 되는 실패 이유
    @Column(length = MAX_ERROR_LENGTH)
    private String error;

    // REVERT가 되돌린 반영(document_changes.id)
    @Column
    private Long revertsChangeId;

    // 반영을 요청한 관리자(users.id)
    @Column(nullable = false)
    private Long createdBy;

    @Column(nullable = false, updatable = false, columnDefinition = "datetime(6)")
    private LocalDateTime createdAt;

    @Column(columnDefinition = "datetime(6)")
    private LocalDateTime finishedAt;

    /**
     * 반영을 시작한다(색인에 넣는 중).
     *
     * @param kind        반영 종류
     * @param method      서버가 고른 방법
     * @param requestJson 받은 요청 본문
     * @param createdBy   요청한 관리자(users.id)
     * @return 저장할 반영
     */
    public static DocumentChange start(Kind kind, Method method, String requestJson, Long createdBy) {
        DocumentChange change = new DocumentChange();
        change.kind = kind;
        change.method = method;
        change.requestJson = requestJson;
        change.createdBy = createdBy;
        change.status = Status.APPLYING;
        return change;
    }

    /**
     * 되돌리기 반영을 시작한다.
     *
     * @param revertsChangeId 되돌릴 반영
     * @param method          서버가 고른 방법
     * @param requestJson     받은 요청 본문
     * @param createdBy       요청한 관리자(users.id)
     * @return 저장할 반영
     */
    public static DocumentChange startRevert(Long revertsChangeId, Method method, String requestJson, Long createdBy) {
        DocumentChange change = start(Kind.REVERT, method, requestJson, createdBy);
        change.revertsChangeId = revertsChangeId;
        return change;
    }

    /**
     * 반영 때 센 미리 보기를 남긴다.
     *
     * @param previewJson 미리 보기 JSON
     */
    public void recordPreview(String previewJson) {
        this.previewJson = previewJson;
    }

    /**
     * 모두 반영됨으로 끝낸다.
     */
    public void markApplied() {
        finish(Status.APPLIED, null);
    }

    /**
     * 실패하고 DB와 색인을 전으로 돌렸음을 기록한다.
     *
     * @param error 화면에 보여도 되는 이유. 500자를 넘으면 자른다
     */
    public void markFailed(String error) {
        finish(Status.FAILED, error);
    }

    /**
     * 돌리기도 실패해 어긋남이 남았음을 기록한다.
     *
     * @param error 화면에 보여도 되는 이유. 500자를 넘으면 자른다
     */
    public void markMismatch(String error) {
        finish(Status.MISMATCH, error);
    }

    /**
     * 뒤 반영이 이 반영을 되돌렸음을 기록한다. 끝난 시각은 그대로 둔다.
     */
    public void markReverted() {
        this.status = Status.REVERTED;
    }

    // 끝난 상태와 시각, 이유를 남긴다
    private void finish(Status status, String error) {
        this.status = status;
        this.error = error == null || error.length() <= MAX_ERROR_LENGTH ? error : error.substring(0, MAX_ERROR_LENGTH);
        this.finishedAt = LocalDateTime.now();
    }

    // 저장 때 만든 시각을 남긴다
    @PrePersist
    void onCreate() {
        this.createdAt = LocalDateTime.now();
    }
}

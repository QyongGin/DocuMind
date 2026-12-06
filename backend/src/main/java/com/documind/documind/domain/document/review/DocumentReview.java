package com.documind.documind.domain.document.review;

import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;

/**
 * 문서 하나의 검토 한 판(#345): 서버가 낸 후보, 관리자가 고치는 초안, 결정. 문서마다 열린 검토는 하나다
 * (DB 생성 칸 {@code open_review_document_id}의 유일 색인).
 *
 * <p>다른 표는 id 값으로만 가리킨다(연관 매핑 없음). FK는 DB가 지킨다.</p>
 */
@Entity
@Table(name = "document_reviews")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DocumentReview {

    private static final int MAX_ERROR_LENGTH = 500;

    /** 검토가 열렸는지. */
    public enum State {
        /** 고치는 중. */
        OPEN,
        /** 반영했거나 승인 안 함으로 닫힘. */
        CLOSED
    }

    /** 관리자의 결정. 결정 전에는 null이다. */
    public enum Decision {
        APPROVE,
        REJECT
    }

    /** 후보를 낸 방법. */
    public enum Method {
        /** 지난 판 물려받기와 기호 규칙. */
        RULE,
        /** 모델(나중). */
        MODEL
    }

    /** 후보 만들기 상태. */
    public enum CandidatesStatus {
        NONE,
        RUNNING,
        READY,
        FAILED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long documentId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private State state;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private Decision decision;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Method method;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private CandidatesStatus candidatesStatus;

    // 화면에 보여도 되는 후보 실패 이유
    @Column(length = MAX_ERROR_LENGTH)
    private String candidatesError;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "JSON")
    private String candidatesJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "JSON")
    private String draftJson;

    // 초안 판 번호. 저장마다 1 늘고, 요청의 판 번호가 다르면 막는다(관리자 둘이 같은 문서를 고치는 경우)
    @Column(nullable = false)
    private int draftVersion;

    // 이 검토를 반영한 기록(document_changes.id)
    @Column
    private Long changeId;

    // 결정한 관리자(users.id)
    @Column
    private Long decidedBy;

    @Column(columnDefinition = "datetime(6)")
    private LocalDateTime decidedAt;

    @Column(nullable = false, updatable = false, columnDefinition = "datetime(6)")
    private LocalDateTime createdAt;

    @Column(nullable = false, columnDefinition = "datetime(6)")
    private LocalDateTime updatedAt;

    /**
     * 문서의 검토를 연다. 후보는 아직 없다.
     *
     * @param documentId 문서 번호
     * @param method     후보를 낼 방법
     * @return 열린 검토
     */
    public static DocumentReview open(Long documentId, Method method) {
        DocumentReview review = new DocumentReview();
        review.documentId = documentId;
        review.method = method;
        review.state = State.OPEN;
        review.candidatesStatus = CandidatesStatus.NONE;
        review.draftVersion = 0;
        return review;
    }

    /**
     * 후보 만들기를 시작한다. 지난 실패 이유는 지운다.
     */
    public void startCandidates() {
        this.candidatesStatus = CandidatesStatus.RUNNING;
        this.candidatesError = null;
    }

    /**
     * 만든 후보를 저장한다.
     *
     * @param candidatesJson 후보 JSON
     */
    public void completeCandidates(String candidatesJson) {
        this.candidatesJson = candidatesJson;
        this.candidatesStatus = CandidatesStatus.READY;
        this.candidatesError = null;
    }

    /**
     * 후보 만들기 실패를 기록한다. 지난 후보는 그대로 둔다.
     *
     * @param reason 화면에 보여도 되는 이유. 500자를 넘으면 자른다
     */
    public void failCandidates(String reason) {
        this.candidatesStatus = CandidatesStatus.FAILED;
        this.candidatesError = truncate(reason);
    }

    /**
     * 초안을 저장하고 판 번호를 1 늘린다.
     *
     * @param draftJson       초안 JSON
     * @param expectedVersion 요청이 읽은 판 번호
     * @throws CustomException 판 번호가 다르면 REVIEW_DRAFT_STALE
     */
    public void saveDraft(String draftJson, int expectedVersion) {
        if (expectedVersion != draftVersion) {
            throw new CustomException(ErrorCode.REVIEW_DRAFT_STALE);
        }
        this.draftJson = draftJson;
        this.draftVersion++;
    }

    /**
     * 관리자의 결정을 기록한다.
     *
     * @param decision  승인이나 승인 안 함
     * @param decidedBy 결정한 관리자(users.id)
     */
    public void decide(Decision decision, Long decidedBy) {
        this.decision = decision;
        this.decidedBy = decidedBy;
        this.decidedAt = LocalDateTime.now();
    }

    /**
     * 결정을 거둔다(승인한 뒤 다시 초안으로 저장). 결정 전 상태라 반영할 수 없다.
     */
    public void clearDecision() {
        this.decision = null;
        this.decidedBy = null;
        this.decidedAt = null;
    }

    /**
     * 검토를 닫는다(반영 성공 또는 승인 안 함).
     *
     * @param changeId 이 검토를 반영한 기록. 승인 안 함이면 null
     */
    public void close(Long changeId) {
        this.state = State.CLOSED;
        this.changeId = changeId;
    }

    // 저장 때 만든 시각과 고친 시각을 남긴다
    @PrePersist
    void onCreate() {
        this.createdAt = LocalDateTime.now();
        this.updatedAt = this.createdAt;
    }

    // 고칠 때마다 고친 시각을 남긴다
    @PreUpdate
    void onUpdate() {
        this.updatedAt = LocalDateTime.now();
    }

    private static String truncate(String reason) {
        return reason == null || reason.length() <= MAX_ERROR_LENGTH ? reason : reason.substring(0, MAX_ERROR_LENGTH);
    }
}

package com.documind.documind.domain.document.notes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 문서 하나의 색인에 반영된 주석 대장 한 장(#345). 행이 있으면 그 문서의 주석은 대장으로 정해져 색인에 들어가 있다.
 * 줄은 {@link TableNote}에 있다. 반영 전 대장 초안은 여기가 아니라 검토 초안에 둔다.
 *
 * <p>다른 표는 id 값으로만 가리킨다(연관 매핑 없음). FK는 DB가 지킨다.</p>
 */
@Entity
@Table(name = "notes_ledgers")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class NotesLedger {

    /** 대장을 넣은 길. */
    public enum Origin {
        /** 지금 대장 파일을 넣음. */
        IMPORTED,
        /** 검토 화면에서 반영. */
        REVIEW
    }

    // documents.id와 같은 값. 문서마다 한 장
    @Id
    private Long documentId;

    // 대장 JSON reviewed.after. 거짓이면 AI 서버가 주석 대장을 무시하고 기호 규칙을 쓴다
    @Column(nullable = false)
    private boolean afterReviewed;

    // 대장 JSON reviewed.before
    @Column(nullable = false)
    private boolean beforeReviewed;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Origin origin;

    // 마지막으로 이 대장을 쓴 반영(document_changes.id). 없으면 null
    @Column
    private Long changeId;

    @Column(nullable = false, columnDefinition = "datetime(6)")
    private LocalDateTime updatedAt;

    /**
     * 대장 한 장을 만든다.
     *
     * @param documentId     문서 번호
     * @param afterReviewed  주석(표 뒤 줄)을 대장으로 정했는지
     * @param beforeReviewed 범례(표 앞 줄)를 대장으로 정했는지
     * @param origin         대장을 넣은 길
     * @param changeId       이 대장을 쓴 반영. 없으면 null
     * @return 저장할 대장
     */
    public static NotesLedger of(Long documentId, boolean afterReviewed, boolean beforeReviewed, Origin origin,
                                 Long changeId) {
        NotesLedger ledger = new NotesLedger();
        ledger.documentId = documentId;
        ledger.update(afterReviewed, beforeReviewed, origin, changeId);
        return ledger;
    }

    /**
     * 대장을 새 반영의 값으로 바꾼다(줄은 {@link TableNote}를 따로 바꾼다).
     *
     * @param afterReviewed  주석을 대장으로 정했는지
     * @param beforeReviewed 범례를 대장으로 정했는지
     * @param origin         대장을 넣은 길
     * @param changeId       이 대장을 쓴 반영. 없으면 null
     */
    public void update(boolean afterReviewed, boolean beforeReviewed, Origin origin, Long changeId) {
        this.afterReviewed = afterReviewed;
        this.beforeReviewed = beforeReviewed;
        this.origin = origin;
        this.changeId = changeId;
    }

    // 저장과 고침 때 시각을 남긴다
    @PrePersist
    @PreUpdate
    void touch() {
        this.updatedAt = LocalDateTime.now();
    }
}

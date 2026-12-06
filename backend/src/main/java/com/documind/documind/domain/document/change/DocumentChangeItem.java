package com.documind.documind.domain.document.change;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 반영 하나의 문서별, 칸별 전후 값(#345). 되돌리기는 after를 before로 다시 반영한다.
 * 값은 글로 적는다(주석 대장은 대장 JSON 글, 없었으면 null).
 */
@Entity
@Table(name = "document_change_items")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DocumentChangeItem {

    /** 바뀐 칸. */
    public enum Field {
        GROUP_KEY, ACADEMIC_YEAR, YEAR_PRIMARY, SEARCH_EXCLUDED, NOTES_LEDGER, REVIEW_STATUS
    }

    /** 이 항목의 색인 반영 상태. */
    public enum IndexStatus {
        /** 색인에 넣기 전. */
        PENDING,
        /** 색인에 넣음. */
        DONE,
        /** 색인과 무관한 칸(예: 대표 문서). */
        SKIPPED,
        /** 색인에 넣지 못함. */
        FAILED,
        /** 넣었다가 전 값으로 돌림. */
        ROLLED_BACK,
        /**
         * 색인 맞추기에서 다시 색인하지 않고 색인의 주석 대장을 그대로 둠: DB에 대장이 없고 색인에만 대장 표시가 있어
         * (또는 확인하지 못해) 다시 색인하면 대장이 사라진다. 대장 넣기 뒤에 다시 맞춘다.
         */
        LEDGER_KEPT
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // document_changes.id
    @Column(nullable = false)
    private Long changeId;

    // documents.id
    @Column(nullable = false)
    private Long documentId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private Field field;

    @Column(columnDefinition = "TEXT")
    private String beforeValue;

    @Column(columnDefinition = "TEXT")
    private String afterValue;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private IndexStatus indexStatus;

    /**
     * 전후 값 하나를 만든다.
     *
     * @param changeId    반영
     * @param documentId  문서
     * @param field       바뀐 칸
     * @param beforeValue 전 값(글). 없었으면 null
     * @param afterValue  뒤 값(글). 비우면 null
     * @param indexStatus 처음 색인 반영 상태(색인과 무관한 칸이면 SKIPPED)
     * @return 저장할 항목
     */
    public static DocumentChangeItem of(Long changeId, Long documentId, Field field, String beforeValue,
                                        String afterValue, IndexStatus indexStatus) {
        DocumentChangeItem item = new DocumentChangeItem();
        item.changeId = changeId;
        item.documentId = documentId;
        item.field = field;
        item.beforeValue = beforeValue;
        item.afterValue = afterValue;
        item.indexStatus = indexStatus;
        return item;
    }

    /**
     * 색인 반영 상태를 바꾼다.
     *
     * @param indexStatus 새 상태
     */
    public void markIndexStatus(IndexStatus indexStatus) {
        this.indexStatus = indexStatus;
    }
}

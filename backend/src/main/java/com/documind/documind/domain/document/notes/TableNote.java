package com.documind.documind.domain.document.notes;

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
 * 색인에 반영된 주석 대장의 줄 하나(#345). 글자는 원문 줄 그대로이고, 원문 줄과 견줄 때는 {@link LineKey}로 바꾼다.
 * 「표 통째로 주석 없음」은 그 표의 행이 없는 것이다.
 */
@Entity
@Table(name = "table_notes")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TableNote {

    /** 표의 어느 쪽 줄인지. */
    public enum Side {
        /** 표 뒤 줄(주석). 대장 JSON after. */
        AFTER,
        /** 표 앞 줄(범례). 대장 JSON before. */
        BEFORE
    }

    /** 줄을 정한 출처. */
    public enum Source {
        /** 지난 판에서 물려받음. */
        INHERITED,
        /** 기호 규칙. */
        RULE,
        /** 관리자가 고름. */
        ADMIN,
        /** 대장 파일. */
        IMPORTED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // notes_ledgers.document_id
    @Column(nullable = false)
    private Long documentId;

    // AI 서버 표 번호
    @Column(nullable = false)
    private int tableNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Side side;

    // 원문 순서(0부터)
    @Column(nullable = false)
    private int lineOrder;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String lineText;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Source source;

    /**
     * 대장 줄 하나를 만든다.
     *
     * @param documentId  문서 번호(대장 한 장)
     * @param tableNumber AI 서버 표 번호
     * @param side        표 뒤(주석)인지 앞(범례)인지
     * @param lineOrder   원문 순서(0부터)
     * @param lineText    원문 줄 글자 그대로
     * @param source      줄을 정한 출처
     * @return 저장할 줄
     */
    public static TableNote of(Long documentId, int tableNumber, Side side, int lineOrder, String lineText,
                               Source source) {
        TableNote note = new TableNote();
        note.documentId = documentId;
        note.tableNumber = tableNumber;
        note.side = side;
        note.lineOrder = lineOrder;
        note.lineText = lineText;
        note.source = source;
        return note;
    }
}

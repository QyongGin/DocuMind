package com.documind.documind.domain.chat;

import java.util.List;

/**
 * 답 하나의 표를 조회한 결과.
 *
 * @param tables  답에 붙이는 표(보여 줄 표 가운데 조회된 것)
 * @param lookups 보여 줄 표마다의 조회 결과. 개발자 모드에 보인다
 */
public record AnswerTables(List<AnswerTable> tables, List<Lookup> lookups) {

    /** 보여 줄 표가 없는 답. */
    static final AnswerTables EMPTY = new AnswerTables(List.of(), List.of());

    /**
     * 표 하나의 조회 결과.
     *
     * @param documentId  문서 번호
     * @param tableNumber 문서 안 표 번호
     * @param title       붙인 표의 제목. 못 붙였으면 null
     * @param reason      못 붙인 이유. 붙였으면 null
     */
    public record Lookup(Long documentId, int tableNumber, String title, String reason) {
    }
}

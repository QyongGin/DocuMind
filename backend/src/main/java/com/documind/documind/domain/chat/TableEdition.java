package com.documind.documind.domain.chat;

/**
 * 같은 표의 한 해 판(#299). 같은 종류 문서의 여러 해 판에서 짝지은 표다.
 *
 * @param academicYear 학년도
 * @param documentId   그 해 문서의 번호
 * @param tableNumber  그 문서 안 표 번호
 */
public record TableEdition(int academicYear, Long documentId, int tableNumber) {

    /**
     * 이 판의 표를 가리키는 값.
     *
     * @return 문서 번호와 표 번호
     */
    TableRef ref() {
        return new TableRef(documentId, tableNumber);
    }
}

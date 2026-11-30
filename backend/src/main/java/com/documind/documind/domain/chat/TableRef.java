package com.documind.documind.domain.chat;

/**
 * 답이 가리킨 근거에 든 표 하나(보여 줄 표). 표 번호는 문서 안 번호라 문서 번호와 함께 쓴다.
 *
 * @param documentId    문서 번호
 * @param tableNumber   문서 안 표 번호
 * @param documentTitle 참고한 문서에 보이는 그 문서의 제목
 */
public record TableRef(Long documentId, int tableNumber, String documentTitle) {
}

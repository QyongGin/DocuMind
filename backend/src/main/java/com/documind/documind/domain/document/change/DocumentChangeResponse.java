package com.documind.documind.domain.document.change;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 반영 하나의 응답(#350, {@code GET /api/admin/changes/{id}}). 화면이 1초마다 읽어 진행을 보인다.
 *
 * @param id                 반영 번호
 * @param kind               반영 종류
 * @param status             상태
 * @param method             서버가 고른 방법
 * @param error              화면에 보여도 되는 실패 이유. 없으면 null
 * @param revertsChangeId    되돌리기면 되돌린 반영. 아니면 null
 * @param createdAt          시작 시각
 * @param finishedAt         끝난 시각. 진행 중이면 null
 * @param createdBy          요청한 관리자 아이디
 * @param revertible         지금 되돌릴 수 있는지(반영됨이고, 대장 넣기와 색인 맞추기가 아니고, 뒤에 같은 문서를 건드린 반영이 없음)
 * @param revertBlockedReason 되돌릴 수 없는 까닭 코드(KIND_NOT_REVERTIBLE, APPLYING, ALREADY_REVERTED, FAILED, MISMATCH,
 *                           NOT_LATEST). 되돌릴 수 있으면 null
 * @param preview            반영 때 센 미리 보기. 없으면 null
 * @param items              문서별 전후 값
 * @param notesLedgerMissing 다시 색인한 문서마다 원문에서 찾지 못한 대장 줄 수(문서 번호 글자 → 수)
 */
public record DocumentChangeResponse(
        Long id,
        DocumentChange.Kind kind,
        DocumentChange.Status status,
        DocumentChange.Method method,
        String error,
        Long revertsChangeId,
        LocalDateTime createdAt,
        LocalDateTime finishedAt,
        String createdBy,
        boolean revertible,
        String revertBlockedReason,
        Map<String, Object> preview,
        List<Item> items,
        Map<String, Integer> notesLedgerMissing
) {

    /**
     * 기록과 항목으로 응답을 만든다.
     *
     * @param change             반영
     * @param items              그 반영의 항목
     * @param createdBy          요청한 관리자 아이디
     * @param revertible         지금 되돌릴 수 있는지
     * @param revertBlockedReason 되돌릴 수 없는 까닭 코드. 되돌릴 수 있으면 null
     * @param preview            미리 보기. 없으면 null
     * @param notesLedgerMissing 못 넣은 대장 줄 수
     * @return 응답
     */
    public static DocumentChangeResponse of(DocumentChange change, List<DocumentChangeItem> items, String createdBy,
                                            boolean revertible, String revertBlockedReason,
                                            Map<String, Object> preview,
                                            Map<String, Integer> notesLedgerMissing) {
        return new DocumentChangeResponse(change.getId(), change.getKind(), change.getStatus(), change.getMethod(),
                change.getError(), change.getRevertsChangeId(), change.getCreatedAt(), change.getFinishedAt(),
                createdBy, revertible, revertBlockedReason, preview, items.stream().map(Item::of).toList(),
                notesLedgerMissing);
    }

    /**
     * 문서 하나, 칸 하나의 전후 값.
     *
     * @param documentId  문서 번호
     * @param field       칸
     * @param before      앞 값(글). 없었으면 null
     * @param after       뒤 값(글). 비웠으면 null
     * @param indexStatus 색인 반영 상태
     */
    public record Item(Long documentId, DocumentChangeItem.Field field, String before, String after,
                       DocumentChangeItem.IndexStatus indexStatus) {

        /**
         * 항목 엔티티로 만든다.
         *
         * @param item 항목
         * @return 응답 항목
         */
        public static Item of(DocumentChangeItem item) {
            return new Item(item.getDocumentId(), item.getField(), item.getBeforeValue(), item.getAfterValue(),
                    item.getIndexStatus());
        }
    }
}

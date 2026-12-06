package com.documind.documind.domain.document.change;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 반영 목록 응답(#351, {@code GET /api/admin/changes}). 최신순이고, 반영 하나의 응답에서 문서별 전후 값(items)을 뺐다.
 *
 * @param changes 반영 한 쪽
 * @param total   거른 반영 전체 수
 * @param page    쪽 번호(0부터)
 * @param size    쪽 크기
 */
public record DocumentChangeListResponse(List<Entry> changes, long total, int page, int size) {

    /**
     * 목록의 반영 하나.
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
     * @param revertible         지금 되돌릴 수 있는지
     * @param revertBlockedReason 되돌릴 수 없는 까닭 코드. 되돌릴 수 있으면 null
     * @param preview            반영 때 센 미리 보기. 없으면 null
     * @param notesLedgerMissing 다시 색인한 문서마다 원문에서 찾지 못한 대장 줄 수
     */
    public record Entry(Long id, DocumentChange.Kind kind, DocumentChange.Status status, DocumentChange.Method method,
                        String error, Long revertsChangeId, LocalDateTime createdAt, LocalDateTime finishedAt,
                        String createdBy, boolean revertible, String revertBlockedReason, Map<String, Object> preview,
                        Map<String, Integer> notesLedgerMissing) {

        /**
         * 반영 하나의 응답에서 항목을 빼고 만든다.
         *
         * @param response 반영 하나의 응답
         * @return 목록의 반영
         */
        public static Entry of(DocumentChangeResponse response) {
            return new Entry(response.id(), response.kind(), response.status(), response.method(), response.error(),
                    response.revertsChangeId(), response.createdAt(), response.finishedAt(), response.createdBy(),
                    response.revertible(), response.revertBlockedReason(), response.preview(), response.notesLedgerMissing());
        }
    }
}

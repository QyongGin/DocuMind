package com.documind.documind.domain.document.change;

import java.util.Map;

/**
 * 반영을 시작한 결과(#350). 다시 색인이나 메타데이터 고치기가 있으면 상태가 APPLYING이고 색인은 뒤에서 넣는다.
 *
 * @param changeId        반영 기록 번호
 * @param status          지금 상태(DB만 고친 반영은 바로 APPLIED)
 * @param method          반영 전체의 방법
 * @param documentMethods 문서마다 고른 방법
 */
public record ChangeResult(Long changeId, DocumentChange.Status status, DocumentChange.Method method,
                           Map<Long, DocumentChange.Method> documentMethods) {

    /**
     * 문서 목록을 복사한다.
     */
    public ChangeResult {
        documentMethods = Map.copyOf(documentMethods);
    }
}

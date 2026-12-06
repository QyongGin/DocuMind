package com.documind.documind.domain.document.check;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * 검사 요청(#366, {@code POST /api/admin/checks}).
 *
 * @param scope      범위
 * @param groupKey   묶음 값(GROUP 범위)
 * @param documentId 문서 번호(DOCUMENT 범위)
 * @param items      고른 항목. 비었거나 없으면 여덟 모두
 */
public record CheckRequest(@NotNull CheckRun.Scope scope, String groupKey, Long documentId, List<CheckItem> items) {

    /**
     * 범위에 맞는 대상이 있는지(DOCUMENT는 문서 번호, GROUP은 묶음 값).
     *
     * @return 맞으면 참
     */
    @AssertTrue(message = "DOCUMENT 범위는 documentId, GROUP 범위는 groupKey가 있어야 해요.")
    public boolean isTargetGiven() {
        if (scope == CheckRun.Scope.DOCUMENT) {
            return documentId != null;
        }
        if (scope == CheckRun.Scope.GROUP) {
            return groupKey != null && !groupKey.isBlank();
        }
        return true;
    }
}

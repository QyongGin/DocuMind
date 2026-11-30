package com.documind.documind.domain.document;

import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;

/**
 * 같은 종류 문서의 여러 해 판 가운데 하나라는 정보다(#299). 모든 칸은 선택이다.
 *
 * @param groupKey       같은 종류 문서를 묶는 값(문서 대장의 묶음 이름에서 연도 마디를 뺀 것). 없으면 null
 * @param searchExcluded 검색 제외 문서인지. 참이면 표 조회만 되고 답의 근거로 검색되지 않는다(해 버튼으로만 보는 지난해 판)
 */
public record DocumentEdition(String groupKey, boolean searchExcluded) {

    /** 판 정보가 없는 문서. */
    public static final DocumentEdition EMPTY = new DocumentEdition(null, false);

    private static final int MAX_GROUP_KEY_LENGTH = 200;

    /**
     * 값을 정리하고 검사한다.
     *
     * @throws CustomException 묶음 값이 너무 길면 INVALID_DOCUMENT_SOURCE
     */
    public DocumentEdition {
        groupKey = groupKey == null || groupKey.isBlank() ? null : groupKey.trim();
        if (groupKey != null && groupKey.length() > MAX_GROUP_KEY_LENGTH) {
            throw new CustomException(ErrorCode.INVALID_DOCUMENT_SOURCE,
                    "문서 묶음 값은 " + MAX_GROUP_KEY_LENGTH + "자 이내여야 합니다.");
        }
    }
}

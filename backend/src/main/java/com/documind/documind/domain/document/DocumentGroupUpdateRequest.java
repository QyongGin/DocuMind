package com.documind.documind.domain.document;

import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;

/**
 * 이미 올린 문서의 묶음 값 한 건(대장 ID로 문서를 찾는다). 관리자 API와 업로드 도구의 채우기 명령이 쓴다.
 *
 * @param ledgerId 문서 대장 ID(필수)
 * @param groupKey 같은 종류 문서를 묶는 값. 비어 있으면 묶음에서 뺀다
 */
public record DocumentGroupUpdateRequest(String ledgerId, String groupKey) {

    /**
     * 형식을 검사한 대장 ID를 돌려준다.
     *
     * @return 앞뒤 공백을 뺀 대장 ID
     * @throws CustomException 대장 ID가 없거나 형식이 틀리면 INVALID_DOCUMENT_SOURCE
     */
    public String requiredLedgerId() {
        String checked = new DocumentSource(ledgerId, null, null, null).ledgerId();
        if (checked == null) {
            throw new CustomException(ErrorCode.INVALID_DOCUMENT_SOURCE, "묶음 값마다 대장 ID가 있어야 합니다.");
        }
        return checked;
    }
}

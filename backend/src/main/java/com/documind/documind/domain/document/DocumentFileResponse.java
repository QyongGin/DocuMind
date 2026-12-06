package com.documind.documind.domain.document;

/**
 * 원본 붙이기 응답(#349).
 *
 * @param documentId    문서 PK
 * @param hasStoredFile 서버에 원본 파일이 있는지
 */
public record DocumentFileResponse(Long documentId, boolean hasStoredFile) {
}

package com.documind.documind.domain.document.notes;

import java.util.List;

/**
 * 주석 대장 넣기 결과(#349).
 *
 * @param changeId           남긴 반영 기록 번호(kind IMPORT)
 * @param documents          대장을 넣은 문서 수
 * @param afterLines         넣은 주석(표 뒤) 줄 수
 * @param beforeLines        넣은 범례(표 앞) 줄 수
 * @param missingDocumentIds 살아 있는 문서가 없어 넣지 않은 문서 번호(요청 순서)
 */
public record NotesLedgerImportResponse(Long changeId, int documents, int afterLines, int beforeLines,
                                        List<Long> missingDocumentIds) {
}

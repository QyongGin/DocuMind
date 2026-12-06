package com.documind.documind.domain.document.notes;

/**
 * 주석 대장 넣기 요청(#349). 도구가 지금 대장 파일을 DB로 한 번 옮길 때 쓴다.
 *
 * @param origin         대장 출처. {@code IMPORTED}만 받는다
 * @param alreadyIndexed 서비스 색인에 이미 그 대장으로 들어가 있는지. 참만 받는다(이 API는 다시 색인하지 않음)
 * @param ledgers        문서 번호(글자)마다 대장 JSON 객체. 한 번에 1~200문서
 */
public record NotesLedgerImportRequest(String origin, Boolean alreadyIndexed, Object ledgers) {
}

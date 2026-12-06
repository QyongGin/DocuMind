package com.documind.documind.global.infra.fastapi;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * FastAPI POST /documents 응답을 역직렬화하는 DTO.
 * FastAPI 응답 형식: {"status": "success", "filename": "...", "chunks": 42}. 주석 대장을 보냈으면 "notes_ledger_missing"이 더해진다.
 */
@Getter
// @NoArgsConstructor: Jackson 역직렬화에 기본 생성자가 필요하다
@NoArgsConstructor
// @AllArgsConstructor: 테스트에서 Mock 응답 생성에 사용한다
@AllArgsConstructor
public class FastApiUploadResponse {

    private String status;
    private String filename;

    // FastAPI가 "chunks"로 내려주므로 JSON 필드명을 명시
    @JsonProperty("chunks")
    private int chunks;

    // 주석 대장 줄 가운데 원문에서 찾지 못해 넣지 못한 줄 수(#345). 대장을 보내지 않았으면 null
    @JsonProperty("notes_ledger_missing")
    private Integer notesLedgerMissing;

    /**
     * 주석 대장 없이 올린 응답을 만든다(테스트 Mock 응답용).
     *
     * @param status   처리 결과
     * @param filename 파일 이름
     * @param chunks   저장한 청크 수
     */
    public FastApiUploadResponse(String status, String filename, int chunks) {
        this(status, filename, chunks, null);
    }
}

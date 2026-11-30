package com.documind.documind.global.infra.fastapi;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * FastAPI GET /documents/{id}/tables 응답 DTO(문서의 표 목록, #299).
 *
 * @param documentId 요청한 문서 번호
 * @param tables     표 목록(표 번호 순서). 표가 없으면 빈 목록
 * @param reason     읽지 못한 이유(load_failed). 읽었으면 null
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FastApiDocumentTablesResponse(
        @JsonProperty("document_id") Long documentId,
        List<Summary> tables,
        String reason
) {

    /**
     * 표 하나의 요약. 같은 표를 짝짓는 데 쓰는 칸만 받는다.
     *
     * @param tableNumber 문서 안 표 번호
     * @param title       표 제목(섹션 경로). 없으면 빈 글
     * @param header      머리글 줄(raw는 구분 줄 포함)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Summary(
            @JsonProperty("table_number") int tableNumber,
            String title,
            List<String> header
    ) {
    }
}

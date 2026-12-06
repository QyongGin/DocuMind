package com.documind.documind.global.infra.fastapi;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * AI 서버 PATCH /documents/{id}/metadata 응답(#345).
 *
 * @param documentId     문서 번호(AI 서버는 글자로 준다)
 * @param updatedEntries 고친 색인 항목 수. 0이면 색인에 그 문서가 없다(오류 아님)
 * @param collections    컬렉션별 고친 항목 수
 * @param fields         고친 칸 이름
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FastApiMetadataPatchResponse(
        @JsonProperty("document_id") String documentId,
        @JsonProperty("updated_entries") int updatedEntries,
        Map<String, Integer> collections,
        List<String> fields
) {
}

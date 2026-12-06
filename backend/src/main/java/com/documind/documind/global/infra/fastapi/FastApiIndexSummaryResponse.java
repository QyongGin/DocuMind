package com.documind.documind.global.infra.fastapi;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * AI 서버 GET /documents/{id}/index-summary 응답(문서 하나의 색인 요약). 검색 문서는 {@code documents}에, 검색 제외 문서는
 * {@code source_blocks}에 들어가므로 컬렉션마다 항목 수를 함께 받는다.
 *
 * @param documentId     문서 번호
 * @param collections    컬렉션 이름마다 이 문서의 항목 수(documents, retrieval_chunks, source_blocks, table_cards)
 * @param groupKeys      항목 메타데이터의 서로 다른 묶음 값. 값 없는 항목이 섞이면 null이 든다
 * @param academicYears  항목 메타데이터의 서로 다른 학년도. 값 없는 항목이 섞이면 null이 든다
 * @param searchExcluded 색인의 검색 제외 표시
 * @param notesReviewed  색인의 주석 대장 표시
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FastApiIndexSummaryResponse(
        @JsonProperty("document_id") Long documentId,
        Map<String, Integer> collections,
        @JsonProperty("group_keys") List<String> groupKeys,
        @JsonProperty("academic_years") List<Integer> academicYears,
        @JsonProperty("search_excluded") boolean searchExcluded,
        @JsonProperty("notes_reviewed") boolean notesReviewed
) {

    /**
     * 컬렉션 하나의 항목 수.
     *
     * @param name 컬렉션 이름
     * @return 항목 수. 응답에 없으면 0
     */
    public int count(String name) {
        Integer count = collections == null ? null : collections.get(name);
        return count == null ? 0 : count;
    }

    /**
     * 네 컬렉션 어디에도 항목이 없는지.
     *
     * @return 모두 0이면 참
     */
    public boolean empty() {
        return collections == null || collections.values().stream().allMatch(count -> count == null || count == 0);
    }
}

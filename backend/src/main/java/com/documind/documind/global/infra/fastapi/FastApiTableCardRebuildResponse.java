package com.documind.documind.global.infra.fastapi;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * AI 서버 POST /table-cards/rebuild 응답(표 소개 글 다시 만들기).
 *
 * @param status             {@code success}, 문서 하나라도 실패하면 {@code partial}
 * @param documents          다시 만든 대상 문서 수
 * @param documentsWithCards 소개 글이 생긴 문서 수
 * @param cards              만든 소개 글 수
 * @param removedCards       지운 옛 소개 글 수
 * @param failed             실패한 문서와 이유
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FastApiTableCardRebuildResponse(
        String status,
        int documents,
        @JsonProperty("documents_with_cards") int documentsWithCards,
        int cards,
        @JsonProperty("removed_cards") int removedCards,
        List<Failure> failed
) {

    /**
     * 실패한 문서가 있는지.
     *
     * @return 실패 목록이 비어 있지 않으면 참
     */
    public boolean hasFailures() {
        return failed != null && !failed.isEmpty();
    }

    /**
     * 실패한 문서 하나.
     *
     * @param documentId 문서 번호(글자)
     * @param error      AI 서버가 남긴 이유(내부 오류 글이므로 화면에 그대로 보이지 않는다)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Failure(@JsonProperty("document_id") String documentId, String error) {
    }
}

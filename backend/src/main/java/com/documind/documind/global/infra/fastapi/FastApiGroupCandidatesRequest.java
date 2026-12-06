package com.documind.documind.global.infra.fastapi;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * AI 서버 POST /review/group-candidates 요청(#345): 대상 문서와 견줄 문서 목록. 대상 문서는 목록에 꼭 있어야 한다.
 *
 * @param documentId 대상 문서
 * @param catalog    견줄 문서 목록(대상 포함)
 */
public record FastApiGroupCandidatesRequest(
        @JsonProperty("document_id") Long documentId,
        List<CatalogEntry> catalog
) {

    /**
     * 문서 목록 한 항목. 대상 문서 번호 말고는 모두 선택이고, 빈 칸은 보내지 않는다.
     *
     * @param documentId   문서 번호
     * @param title        제목(게시 제목, 없으면 원본 파일 이름)
     * @param parentTitle  첨부면 게시글 제목
     * @param board        게시판
     * @param postedAt     게시일(YYYY-MM-DD)
     * @param academicYear 학년도
     * @param groupKey     묶음 값
     * @param postKey      같은 글의 본문과 첨부가 같은 값(첨부는 게시글 주소, 글은 자기 주소). 없으면 AI 서버가 제목과 게시일로 짐작한다
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CatalogEntry(
            @JsonProperty("document_id") Long documentId,
            String title,
            @JsonProperty("parent_title") String parentTitle,
            String board,
            @JsonProperty("posted_at") String postedAt,
            @JsonProperty("academic_year") Integer academicYear,
            @JsonProperty("group_key") String groupKey,
            @JsonProperty("post_key") String postKey
    ) {
    }
}

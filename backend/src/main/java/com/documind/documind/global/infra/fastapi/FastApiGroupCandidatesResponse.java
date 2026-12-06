package com.documind.documind.global.infra.fastapi;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * AI 서버 POST /review/group-candidates 응답(#345): 묶음 후보 구성원, 학년도 후보, 약한 구성원.
 *
 * @param documentId 대상 문서(글자)
 * @param method     후보를 낸 방법(지금은 RULE)
 * @param year       고른 학년도와 근거 종류. 없으면 null
 * @param years      학년도 후보 전부
 * @param members    묶음 후보 구성원(신호가 많이 겹친 순)
 * @param weak       약한 구성원
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FastApiGroupCandidatesResponse(
        @JsonProperty("document_id") String documentId,
        String method,
        YearChoice year,
        List<YearCandidate> years,
        List<Member> members,
        List<Weak> weak
) {

    /**
     * 고른 학년도.
     *
     * @param year   학년도
     * @param source 근거 종류(예: 제목 학년도)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record YearChoice(Integer year, String source) {
    }

    /**
     * 학년도 후보 하나.
     *
     * @param year     학년도
     * @param source   근거 종류(예: 제목 학년도, 제목 수, 게시일)
     * @param evidence 근거 줄 글자
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record YearCandidate(Integer year, String source, String evidence) {
    }

    /**
     * 묶음 후보 구성원 하나.
     *
     * @param documentId   문서 번호(글자)
     * @param title        제목
     * @param academicYear 학년도
     * @param groupKey     지금 묶음 값
     * @param signals      겹친 신호
     * @param edition      해만 다른 판으로 보이는지
     * @param renamed      제목은 다른데 표가 겹치는 짝인지
     * @param evidence     신호별 근거(열쇠 그대로: title 글자, header와 body 객체). 없는 신호는 열쇠가 빠진다
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Member(
            @JsonProperty("document_id") String documentId,
            String title,
            @JsonProperty("academic_year") Integer academicYear,
            @JsonProperty("group_key") String groupKey,
            Signals signals,
            boolean edition,
            boolean renamed,
            Map<String, Object> evidence
    ) {
    }

    /**
     * 구성원과 대상 문서 사이에 겹친 신호.
     *
     * @param title       제목
     * @param header      표 머리
     * @param body        본문 줄
     * @param boardFormat 게시판과 파일 형식
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Signals(
            boolean title,
            boolean header,
            boolean body,
            @JsonProperty("board_format") boolean boardFormat
    ) {
    }

    /**
     * 약한 구성원(지금 묶음에 있지만 대상과 신호가 약함).
     *
     * @param documentId          문서 번호(글자)
     * @param reason              까닭
     * @param bestTitleSimilarity 다른 구성원과의 가장 높은 제목 닮음
     * @param closest             가장 닮은 구성원 문서 번호(글자)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Weak(
            @JsonProperty("document_id") String documentId,
            String reason,
            @JsonProperty("best_title_similarity") Double bestTitleSimilarity,
            String closest
    ) {
    }
}

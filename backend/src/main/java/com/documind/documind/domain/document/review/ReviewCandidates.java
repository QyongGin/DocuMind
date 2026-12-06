package com.documind.documind.domain.document.review;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 서버가 낸 후보(#358). {@code document_reviews.candidates_json}에 이 모양으로 둔다. 후보를 내는 것은 규칙뿐이다(AI 서버의
 * 묶음 후보와 기호 규칙, 지난 판 대장 물려받기). 모델을 부르지 않는다.
 *
 * @param group              묶음 후보(신호가 많이 겹친 순). 묶음 값이 없는 구성원은 묶음 값 null인 후보 하나로 모인다
 * @param yearChosen         AI 서버가 고른 학년도와 근거 종류. 없으면 null
 * @param year               학년도 후보 전부
 * @param notesInheritedFrom 대장을 물려받은 지난 판. 없으면 null
 * @param notes              표 번호마다 물려받은 줄(줄 비교 글자). 화면 응답에는 줄마다 출처로 풀어 싣는다
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReviewCandidates(List<GroupCandidate> group, YearChoice yearChosen, List<YearCandidate> year,
                               InheritedFrom notesInheritedFrom, Map<Integer, InheritedTable> notes) {

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * 빈 목록을 채운다.
     */
    public ReviewCandidates {
        group = group == null ? List.of() : List.copyOf(group);
        year = year == null ? List.of() : List.copyOf(year);
        notes = notes == null ? new TreeMap<>() : new TreeMap<>(notes);
    }

    /**
     * 저장된 후보 글을 읽는다.
     *
     * @param json 후보 JSON 글
     * @return 후보. 글이 null이면 null
     */
    public static ReviewCandidates read(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.readValue(json, ReviewCandidates.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("검토 후보 JSON 모양이 올바르지 않습니다.", e);
        }
    }

    /**
     * 저장할 후보 글.
     *
     * @return 후보 JSON 글
     */
    public String toJson() {
        try {
            return JSON.writeValueAsString(this);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("검토 후보를 JSON으로 만들지 못했습니다.", e);
        }
    }

    /**
     * 묶음 후보 하나.
     *
     * @param groupKey      묶음 값. null이면 아직 묶음이 없는 문서끼리의 새 묶음 후보
     * @param documentCount 묶음의 문서 수(새 묶음 후보는 구성원 수)
     * @param years         묶음 문서의 학년도(오름차순)
     * @param members       후보 구성원(AI 서버 응답 순서)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GroupCandidate(String groupKey, int documentCount, List<Integer> years, List<Member> members) {
    }

    /**
     * 묶음 후보 구성원 하나.
     *
     * @param documentId   문서 번호
     * @param title        제목
     * @param academicYear 학년도
     * @param postedAt     게시일(YYYY-MM-DD). 모르면 null
     * @param groupKey     지금 묶음 값
     * @param edition      해만 다른 판으로 보이는지
     * @param renamed      제목은 다른데 표가 겹치는 짝인지
     * @param signals      겹친 신호
     * @param evidence     신호별 근거(AI 서버 값 그대로)
     * @param weak         지금 묶음에 있지만 신호가 약한 문서인지
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Member(Long documentId, String title, Integer academicYear, String postedAt, String groupKey,
                         boolean edition, boolean renamed, Signals signals, Map<String, Object> evidence,
                         boolean weak) {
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
    public record Signals(boolean title, boolean header, boolean body, boolean boardFormat) {
    }

    /**
     * 고른 학년도.
     *
     * @param year   학년도
     * @param source 근거 종류
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record YearChoice(Integer year, String source) {
    }

    /**
     * 학년도 후보 하나.
     *
     * @param year     학년도
     * @param source   근거 종류
     * @param evidence 근거 줄 글자
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record YearCandidate(Integer year, String source, String evidence) {
    }

    /**
     * 대장을 물려받은 지난 판.
     *
     * @param documentId   문서 번호
     * @param academicYear 학년도
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record InheritedFrom(Long documentId, Integer academicYear) {
    }

    /**
     * 표 하나가 물려받은 줄.
     *
     * @param fromDocumentId  지난 판 문서
     * @param fromTableNumber 지난 판의 짝 표 번호
     * @param after           물려받은 주석 줄의 줄 비교 글자
     * @param before          물려받은 범례 줄의 줄 비교 글자
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record InheritedTable(Long fromDocumentId, int fromTableNumber, List<String> after, List<String> before) {

        /**
         * 빈 목록을 채운다.
         */
        public InheritedTable {
            after = after == null ? List.of() : List.copyOf(after);
            before = before == null ? List.of() : List.copyOf(before);
        }
    }
}

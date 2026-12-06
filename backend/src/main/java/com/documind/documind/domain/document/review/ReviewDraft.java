package com.documind.documind.domain.document.review;

import com.documind.documind.domain.document.notes.TableNote;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 검토 초안(#358): 관리자가 고치는 중인 값. {@code document_reviews.draft_json}에 이 모양으로 둔다.
 *
 * <p>칸이 없거나 null이면 「아직 정하지 않은 칸」이다. 후보 만들기는 이런 빈 칸만 채우고 정한 칸은 덮지 않는다. 표 주석은
 * 표 번호 열쇠가 있으면 정한 것이다(줄이 비어 있으면 「주석 없음」). 줄은 번호와 글자를 함께 적어, 다시 색인 뒤 줄 번호가
 * 바뀌어도 글자(줄 비교 글자)로 다시 맞춘다.</p>
 *
 * @param groupKey     묶음 값. null이면 묶음 없음
 * @param memberIds    이 문서와 같은 묶음에 있을 다른 문서
 * @param academicYear 학년도
 * @param yearPrimary  그 해의 대표 문서인지
 * @param searchable   승인 뒤 검색에 넣을지
 * @param notes        표 주석과 범례. null이면 대장을 건드리지 않는다
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReviewDraft(String groupKey, List<Long> memberIds, Integer academicYear, Boolean yearPrimary,
                         Boolean searchable, Notes notes) {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** 아무 칸도 정하지 않은 초안. */
    public static final ReviewDraft EMPTY = new ReviewDraft(null, null, null, null, null, null);

    /**
     * 저장된 초안 글을 읽는다.
     *
     * @param json 초안 JSON 글. null이면 빈 초안
     * @return 초안
     * @throws IllegalStateException 모양이 틀리면
     */
    public static ReviewDraft read(String json) {
        if (json == null || json.isBlank()) {
            return EMPTY;
        }
        try {
            return JSON.readValue(json, ReviewDraft.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("검토 초안 JSON 모양이 올바르지 않습니다.", e);
        }
    }

    /**
     * 저장할 초안 글.
     *
     * @return 초안 JSON 글
     */
    public String toJson() {
        try {
            return JSON.writeValueAsString(this);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("검토 초안을 JSON으로 만들지 못했습니다.", e);
        }
    }

    /**
     * 묶음 값과 같은 묶음 문서를 바꾼 초안.
     *
     * @param key     묶음 값
     * @param members 같은 묶음 문서
     * @return 새 초안
     */
    public ReviewDraft withGroup(String key, List<Long> members) {
        return new ReviewDraft(key, members, academicYear, yearPrimary, searchable, notes);
    }

    /**
     * 학년도를 바꾼 초안.
     *
     * @param year 학년도
     * @return 새 초안
     */
    public ReviewDraft withAcademicYear(Integer year) {
        return new ReviewDraft(groupKey, memberIds, year, yearPrimary, searchable, notes);
    }

    /**
     * 대표 문서와 검색 넣기를 바꾼 초안.
     *
     * @param primary 대표 문서인지
     * @param search  검색에 넣을지
     * @return 새 초안
     */
    public ReviewDraft withFlags(Boolean primary, Boolean search) {
        return new ReviewDraft(groupKey, memberIds, academicYear, primary, search, notes);
    }

    /**
     * 표 주석을 바꾼 초안.
     *
     * @param changed 표 주석
     * @return 새 초안
     */
    public ReviewDraft withNotes(Notes changed) {
        return new ReviewDraft(groupKey, memberIds, academicYear, yearPrimary, searchable, changed);
    }

    /**
     * 초안의 표 주석과 범례.
     *
     * @param afterReviewed  주석(표 뒤 줄)을 대장으로 정하는지
     * @param beforeReviewed 범례(표 앞 줄)를 대장으로 정하는지
     * @param tables         표 번호마다 고른 줄. 열쇠가 있는 표는 정한 것이다
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Notes(boolean afterReviewed, boolean beforeReviewed, Map<Integer, Table> tables) {

        /**
         * 표 번호 차례로 복사한다.
         */
        public Notes {
            tables = tables == null ? new TreeMap<>() : new TreeMap<>(tables);
        }
    }

    /**
     * 표 하나에서 고른 줄.
     *
     * @param after  주석 줄(원문 순서)
     * @param before 범례 줄(원문 순서)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Table(List<Line> after, List<Line> before) {

        /**
         * 빈 목록을 채운다.
         */
        public Table {
            after = after == null ? List.of() : List.copyOf(after);
            before = before == null ? List.of() : List.copyOf(before);
        }

        /**
         * 한쪽 줄.
         *
         * @param side 쪽
         * @return 그 쪽 줄
         */
        public List<Line> side(TableNote.Side side) {
            return side == TableNote.Side.AFTER ? after : before;
        }
    }

    /**
     * 고른 줄 하나.
     *
     * @param n      table-context의 줄 번호(1부터, 고를 때의 값)
     * @param text   줄 글자 그대로
     * @param source 줄을 고른 출처(물려받기, 기호 규칙, 관리자)
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Line(Integer n, String text, TableNote.Source source) {
    }
}

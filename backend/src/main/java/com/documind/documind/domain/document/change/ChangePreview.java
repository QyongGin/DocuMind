package com.documind.documind.domain.document.change;

import com.documind.documind.domain.document.EditionFinder;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;

/**
 * 반영 미리 보기(#351, 6-7절). 작업 전후에 바뀌는 묶음 모두의 문서 모든 표를 세어, 해 탭이 뜨는 표가 어떻게 바뀌는지 보인다.
 * 검토 미리 보기(7번)와 묶음 작업 미리 보기(12번)가 응답으로 쓰고, 반영할 때 {@code preview_json}으로 남긴다.
 *
 * @param tablesBefore 작업 전 해 탭이 뜨는 표 수
 * @param tablesAfter  작업 뒤 해 탭이 뜨는 표 수
 * @param gained       작업 뒤 새로 탭이 뜨는 표
 * @param lost         작업 뒤 탭이 사라지는 표(까닭 포함)
 * @param unchanged    전후 모두 탭이 뜨는 표 수
 * @param groups       센 묶음마다 전후 문서 수(묶음 값 차례)
 * @param warnings     작업 뒤 상태의 경고
 */
public record ChangePreview(int tablesBefore, int tablesAfter, List<Table> gained, List<Table> lost, int unchanged,
                            List<Group> groups, List<Warning> warnings) {

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * {@code document_changes.preview_json}에 남길 JSON.
     *
     * @return JSON 글
     */
    public String toJson() {
        try {
            return JSON.writeValueAsString(this);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("미리 보기를 JSON으로 만들지 못했습니다.", e);
        }
    }

    /** 경고 종류. */
    public enum WarningCode {
        /** 한 해에 짝 표가 둘 이상이라 그 해가 탭에서 빠진다. 대표 문서를 고르면 풀린다. */
        MULTI_MATCH_IN_YEAR,
        /** 묶음에 든 문서에 학년도가 없어 탭에 들지 않는다. */
        YEAR_MISSING,
        /** 작업이 건드린 묶음 가운데 작업 뒤 문서가 하나뿐인 묶음(해 탭이 뜨지 않는다). */
        GROUP_EMPTIED
    }

    /**
     * 탭이 생기거나 사라지는 표 하나.
     *
     * @param documentId  문서 번호
     * @param tableNumber 표 번호
     * @param title       표 제목. 없으면 null
     * @param years       탭의 해(최근 해 먼저). 얻은 표는 뒤, 잃은 표는 앞 상태의 해
     * @param reason      잃은 까닭. 얻은 표면 null(응답에 없음)
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Table(Long documentId, int tableNumber, String title, List<Integer> years,
                        EditionFinder.Reason reason) {
    }

    /**
     * 묶음 하나의 전후 문서 수.
     *
     * @param groupKey        묶음 값
     * @param documentsBefore 작업 전 문서 수
     * @param documentsAfter  작업 뒤 문서 수
     */
    public record Group(String groupKey, int documentsBefore, int documentsAfter) {
    }

    /**
     * 경고 하나.
     *
     * @param code         종류
     * @param groupKey     묶음 값
     * @param academicYear 해(MULTI_MATCH_IN_YEAR). 아니면 null(응답에 없음)
     * @param documentId   문서(YEAR_MISSING). 아니면 null(응답에 없음)
     * @param message      화면 문구
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Warning(WarningCode code, String groupKey, Integer academicYear, Long documentId, String message) {
    }
}

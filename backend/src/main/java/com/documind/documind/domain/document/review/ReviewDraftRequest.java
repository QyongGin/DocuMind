package com.documind.documind.domain.document.review;

import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.Map;

/**
 * 초안 저장과 결정 요청(#358, PUT /api/admin/documents/{id}/review). 화면은 늘 모든 칸을 보낸다.
 *
 * @param draftVersion 읽은 초안 판 번호. 지금 판과 다르면 409
 * @param decision     저장만, 승인, 승인 안 함
 * @param groupKey     묶음 값. null이나 빈 글이면 묶음 없음
 * @param memberIds    이 문서와 같은 묶음에 있을 다른 문서
 * @param academicYear 학년도(1990~2100). null 허용
 * @param yearPrimary  대표 문서인지. null이면 거짓
 * @param searchable   승인 뒤 검색에 넣을지. null이면 참
 * @param notes        표 주석. null이면 대장을 건드리지 않는다
 */
public record ReviewDraftRequest(@NotNull Integer draftVersion, @NotNull Decision decision, String groupKey,
                                 List<Long> memberIds, Integer academicYear, Boolean yearPrimary, Boolean searchable,
                                 NotesRequest notes) {

    /** 결정. */
    public enum Decision {
        /** 저장만. 승인했던 검토면 결정을 거둔다. */
        DRAFT,
        /** 승인. 반영할 수 있다. */
        APPROVE,
        /** 승인 안 함. 검토를 닫고 검색 제외로 남긴다. */
        REJECT
    }

    /**
     * 표 주석.
     *
     * @param afterReviewed  주석을 대장으로 정하는지
     * @param beforeReviewed 범례를 대장으로 정하는지
     * @param tables         표 번호(글자)마다 고른 줄 번호
     */
    public record NotesRequest(boolean afterReviewed, boolean beforeReviewed, Map<String, TableRequest> tables) {
    }

    /**
     * 표 하나에서 고른 줄 번호(table-context의 {@code n}).
     *
     * @param after  주석 줄 번호
     * @param before 범례 줄 번호
     */
    public record TableRequest(List<Integer> after, List<Integer> before) {
    }
}

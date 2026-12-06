package com.documind.documind.domain.document.group;

import java.util.List;

/**
 * 묶음 목록 응답(#366, {@code GET /api/admin/document-groups}).
 *
 * @param total  거른 묶음 수
 * @param groups 한 쪽의 묶음(문서 수 많은 순)
 */
public record GroupListResponse(int total, List<Group> groups) {

    /**
     * 묶음 하나의 요약.
     *
     * @param groupKey         묶음 값
     * @param documentCount    살아 있는 문서 수
     * @param years            학년도(작은 해 먼저, 겹침 없음)
     * @param multiDocYears    해 탭에 드는 문서가 둘 이상인 해
     * @param missingYearCount 학년도가 빈 문서 수
     * @param pendingCount     검토 대기 문서 가운데 초안 묶음이 이 묶음인 수
     */
    public record Group(String groupKey, int documentCount, List<Integer> years, List<MultiDocYear> multiDocYears,
                        int missingYearCount, int pendingCount) {
    }

    /**
     * 문서가 둘 이상인 해.
     *
     * @param academicYear      학년도
     * @param documentCount     그 해 문서 수
     * @param primaryDocumentId 그 해의 대표 문서. 없으면 null(그 해가 해 탭에서 빠질 수 있음)
     */
    public record MultiDocYear(int academicYear, int documentCount, Long primaryDocumentId) {
    }
}

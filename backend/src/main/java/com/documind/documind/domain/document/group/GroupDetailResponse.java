package com.documind.documind.domain.document.group;

import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.change.DocumentChange;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 묶음 하나 응답(#366, {@code GET /api/admin/document-groups/detail}).
 *
 * @param groupKey  묶음 값
 * @param documents 문서(학년도 큰 순, 같은 해는 번호 순, 학년도 없는 문서는 끝)
 * @param years     해마다 문서와 대표(학년도 큰 순, 학년도 없는 문서는 빠짐)
 * @param tabs      해 탭이 뜨는 표 수와 안 뜨는 까닭
 */
public record GroupDetailResponse(String groupKey, List<Member> documents, List<Year> years, Tabs tabs) {

    /**
     * 묶음의 문서 하나.
     *
     * @param documentId       문서 번호
     * @param originalName     올린 파일 이름
     * @param academicYear     학년도. 없으면 null
     * @param yearPrimary      그 해의 대표 문서인지
     * @param reviewStatus     검토 상태. 검토를 거치지 않았으면 null
     * @param searchExcluded   검색 제외인지
     * @param postedAt         게시일(없으면 올린 날)
     * @param tableCount       표 수(AI 서버에서 읽지 못하면 0)
     * @param lastChangeStatus 이 문서를 건드린 가장 최근 반영의 상태. 없으면 null(MISMATCH면 색인 맞추기가 필요)
     */
    public record Member(Long documentId, String originalName, Integer academicYear, boolean yearPrimary,
                         DocumentReviewStatus reviewStatus, boolean searchExcluded, LocalDate postedAt,
                         int tableCount, DocumentChange.Status lastChangeStatus) {
    }

    /**
     * 한 해의 문서.
     *
     * @param academicYear      학년도
     * @param documentIds       그 해 문서(번호 차례)
     * @param primaryDocumentId 대표 문서. 없으면 null
     * @param multi             문서가 둘 이상인지
     */
    public record Year(int academicYear, List<Long> documentIds, Long primaryDocumentId, boolean multi) {
    }

    /**
     * 해 탭 수.
     *
     * @param tablesWithTabs    탭이 뜨는 표 수
     * @param tablesWithoutTabs 탭이 안 뜨는 표 수
     * @param reasons           안 뜨는 까닭({@code EditionFinder.Reason} 이름)마다 표 수
     */
    public record Tabs(int tablesWithTabs, int tablesWithoutTabs, Map<String, Integer> reasons) {
    }
}

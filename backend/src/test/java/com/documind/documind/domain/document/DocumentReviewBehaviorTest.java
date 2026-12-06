package com.documind.documind.domain.document;

import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 관리자 문서 검토에 쓰는 {@link Document} 행위 메서드 단위 테스트(가나대학 지어낸 데이터).
 */
class DocumentReviewBehaviorTest {

    private static final String GROUP = "가나대학 장학금 안내";

    @Test
    @DisplayName("새 칸의 처음 값: 검토 상태 없음, 원본 없음, 대표 아님")
    void defaults() {
        Document document = scholarship(2026);

        assertNull(document.getReviewStatus());
        assertNull(document.getStoredFilePath());
        assertFalse(document.hasStoredFile());
        assertFalse(document.isYearPrimary());
        assertNull(document.getNotesLedgerMissing());
    }

    @Test
    @DisplayName("묶음 값이 바뀌면 대표 표시가 꺼진다")
    void changingGroupKeyClearsPrimary() {
        Document document = primaryScholarship(2026);

        document.changeGroupKey("가나대학 등록금 안내");

        assertEquals("가나대학 등록금 안내", document.getGroupKey());
        assertFalse(document.isYearPrimary());
    }

    @Test
    @DisplayName("묶음에서 빼면(null) 대표 표시가 꺼진다")
    void removingGroupKeyClearsPrimary() {
        Document document = primaryScholarship(2026);

        document.changeGroupKey(null);

        assertNull(document.getGroupKey());
        assertFalse(document.isYearPrimary());
    }

    @Test
    @DisplayName("학년도가 바뀌면 대표 표시가 꺼진다")
    void changingAcademicYearClearsPrimary() {
        Document document = primaryScholarship(2026);

        document.changeAcademicYear(2025);

        assertEquals(2025, document.getAcademicYear());
        assertFalse(document.isYearPrimary());
    }

    @Test
    @DisplayName("같은 값으로 고치면 대표 표시는 그대로다")
    void sameValuesKeepPrimary() {
        Document document = primaryScholarship(2026);

        document.changeGroupKey(" " + GROUP + " ");
        document.changeAcademicYear(2026);

        assertTrue(document.isYearPrimary());
    }

    @Test
    @DisplayName("학년도 범위를 벗어나면 막는다")
    void invalidAcademicYear() {
        Document document = scholarship(2026);

        CustomException exception = assertThrows(CustomException.class, () -> document.changeAcademicYear(1800));

        assertEquals(ErrorCode.INVALID_DOCUMENT_SOURCE, exception.getErrorCode());
        assertEquals(2026, document.getAcademicYear());
    }

    @Test
    @DisplayName("대표 문서는 묶음과 학년도가 모두 있어야 고를 수 있다")
    void choosePrimaryNeedsGroupAndYear() {
        Document noGroup = scholarship(2026);
        Document noYear = scholarship(null);
        noYear.changeGroupKey(GROUP);

        assertEquals(ErrorCode.GROUP_CHANGE_INVALID,
                assertThrows(CustomException.class, noGroup::choosePrimary).getErrorCode());
        assertEquals(ErrorCode.GROUP_CHANGE_INVALID,
                assertThrows(CustomException.class, noYear::choosePrimary).getErrorCode());
        assertFalse(noGroup.isYearPrimary());
        assertFalse(noYear.isYearPrimary());
    }

    @Test
    @DisplayName("대표 표시를 끌 수 있다")
    void clearPrimary() {
        Document document = primaryScholarship(2026);

        document.clearPrimary();

        assertFalse(document.isYearPrimary());
    }

    @Test
    @DisplayName("검토 대기: 검색 제외, 묶음 비움, 대표 아님")
    void markPendingReview() {
        Document document = primaryScholarship(2026);

        document.markPendingReview();

        assertEquals(DocumentReviewStatus.PENDING, document.getReviewStatus());
        assertTrue(document.isSearchExcluded());
        assertNull(document.getGroupKey());
        assertFalse(document.isYearPrimary());
        assertEquals(2026, document.getAcademicYear());
    }

    @Test
    @DisplayName("승인: 검토 대기와 검토 전 문서(NULL)는 승인됨이 된다")
    void approveReview() {
        Document pending = scholarship(2026);
        pending.markPendingReview();
        Document legacy = scholarship(2025);

        pending.approveReview();
        legacy.approveReview();

        assertEquals(DocumentReviewStatus.APPROVED, pending.getReviewStatus());
        assertEquals(DocumentReviewStatus.APPROVED, legacy.getReviewStatus());
    }

    @Test
    @DisplayName("승인 안 함 문서는 검토를 다시 열어야 승인할 수 있다")
    void rejectedNeedsReopen() {
        Document document = scholarship(2026);
        document.markPendingReview();
        document.rejectReview();

        assertEquals(DocumentReviewStatus.REJECTED, document.getReviewStatus());
        assertTrue(document.isSearchExcluded());
        assertEquals(ErrorCode.REVIEW_NOT_DECIDED,
                assertThrows(CustomException.class, document::approveReview).getErrorCode());

        document.reopenReview();
        document.approveReview();

        assertEquals(DocumentReviewStatus.APPROVED, document.getReviewStatus());
    }

    @Test
    @DisplayName("승인 안 함은 검토 대기 문서만, 다시 열기는 승인 안 함 문서만 된다")
    void rejectAndReopenOnlyFromTheirStates() {
        Document legacy = scholarship(2026);

        assertEquals(ErrorCode.REVIEW_INVALID,
                assertThrows(CustomException.class, legacy::rejectReview).getErrorCode());
        assertEquals(ErrorCode.REVIEW_INVALID,
                assertThrows(CustomException.class, legacy::reopenReview).getErrorCode());
        assertNull(legacy.getReviewStatus());
    }

    @Test
    @DisplayName("검색 제외를 바꿀 수 있다(승인 때 「검색에 넣기」)")
    void changeSearchExcluded() {
        Document document = scholarship(2026);
        document.markPendingReview();

        document.changeSearchExcluded(false);

        assertFalse(document.isSearchExcluded());
    }

    @Test
    @DisplayName("원본 위치를 기록한다. 빈 글이나 500자를 넘으면 막는다")
    void storeOriginal() {
        Document document = scholarship(2026);

        document.storeOriginal(" 912/가나대학_2026학년도_장학금_안내.pdf ");

        assertEquals("912/가나대학_2026학년도_장학금_안내.pdf", document.getStoredFilePath());
        assertTrue(document.hasStoredFile());
        assertThrows(IllegalArgumentException.class, () -> document.storeOriginal(" "));
        assertThrows(IllegalArgumentException.class, () -> document.storeOriginal("a".repeat(501)));
        assertEquals("912/가나대학_2026학년도_장학금_안내.pdf", document.getStoredFilePath());
    }

    @Test
    @DisplayName("대장 없이 색인하면 못 넣은 줄 수는 null이다")
    void recordNotesLedgerMissing() {
        Document document = scholarship(2026);

        document.recordNotesLedgerMissing(2);
        assertEquals(2, document.getNotesLedgerMissing());

        document.recordNotesLedgerMissing(null);
        assertNull(document.getNotesLedgerMissing());
    }

    private static Document scholarship(Integer academicYear) {
        DocumentSource source = new DocumentSource(null, null, null, academicYear);
        return Document.create(null, null, "stored.pdf", "가나대학_장학금_안내.pdf", 100L,
                "application/pdf", source, null);
    }

    private static Document primaryScholarship(int academicYear) {
        Document document = scholarship(academicYear);
        document.changeGroupKey(GROUP);
        document.choosePrimary();
        assertTrue(document.isYearPrimary());
        return document;
    }
}

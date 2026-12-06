package com.documind.documind.domain.document;

import com.documind.documind.domain.chat.TableEdition;
import com.documind.documind.domain.document.EditionFinder.Candidate;
import com.documind.documind.domain.document.EditionFinder.Reason;
import com.documind.documind.domain.document.EditionFinder.Result;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse.Summary;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 해 탭 판 찾기(#351): 대표 문서, 검토 대기 제외, 탭이 뜨지 않는 까닭. 데이터는 지어낸 학교(가나대학)다.
 */
class EditionFinderTest {

    private static final String GROUP = "가나대학 학사일정";
    // 학사일정 표 하나. 머리글이 같으면 짝이다
    private static final List<Summary> CALENDAR = List.of(new Summary(1, "학사일정", List.of("|월|일정|비고|", "|---|---|---|")));
    private static final Map<Long, List<Summary>> TABLES = Map.of(620L, CALENDAR, 621L, CALENDAR, 590L, CALENDAR,
            591L, CALENDAR);

    private static final Candidate Y2026 = doc(620L, 2026, false, null);

    @Test
    @DisplayName("다른 해 문서에 짝 표가 하나씩이면 탭이 뜨고 최근 해 먼저다")
    void editionsSortedByYear() {
        Result result = find(Y2026, doc(590L, 2025, false, null));

        assertTrue(result.hasTabs());
        assertNull(result.reason());
        assertEquals(List.of(new TableEdition(2026, 620L, 1), new TableEdition(2025, 590L, 1)), result.editions());
    }

    @Test
    @DisplayName("한 해에 짝 표가 둘이면 그 해를 빼고, 남은 판이 하나면 MULTI_MATCH_IN_YEAR다")
    void multiMatchYearDropped() {
        Result result = find(Y2026, doc(590L, 2025, false, null), doc(591L, 2025, false, null));

        assertFalse(result.hasTabs());
        assertEquals(Reason.MULTI_MATCH_IN_YEAR, result.reason());
        assertEquals(Set.of(2025), result.multiMatchYears());
    }

    @Test
    @DisplayName("한 해에 문서가 둘이어도 대표 문서가 있으면 그 문서의 표로 그 해가 남는다")
    void primaryKeepsYear() {
        Result result = find(Y2026, doc(590L, 2025, false, null), doc(591L, 2025, true, null));

        assertEquals(List.of(new TableEdition(2026, 620L, 1), new TableEdition(2025, 591L, 1)), result.editions());
    }

    @Test
    @DisplayName("검토 대기와 승인 안 함 문서는 다른 해 판에 들지 않는다")
    void pendingOthersExcluded() {
        Result result = find(Y2026, doc(590L, 2025, false, DocumentReviewStatus.PENDING),
                doc(591L, 2024, false, DocumentReviewStatus.REJECTED));

        assertEquals(Reason.NO_OTHER_YEAR, result.reason());
        assertTrue(result.editions().isEmpty());
    }

    @Test
    @DisplayName("검토 대기 문서가 같은 해에 있어도 대표 없이 남은 한 문서로 그 해가 뜬다")
    void pendingDoesNotMakeMultiMatch() {
        Result result = find(Y2026, doc(590L, 2025, false, null), doc(591L, 2025, false, DocumentReviewStatus.PENDING));

        assertEquals(List.of(new TableEdition(2026, 620L, 1), new TableEdition(2025, 590L, 1)), result.editions());
    }

    @Test
    @DisplayName("대상 문서가 검토 대기면 탭이 없다(REVIEW_PENDING)")
    void pendingTarget() {
        Candidate pending = doc(620L, 2026, false, DocumentReviewStatus.PENDING);

        assertEquals(Reason.REVIEW_PENDING, find(pending, doc(590L, 2025, false, null)).reason());
    }

    @Test
    @DisplayName("까닭: 묶음 없음, 학년도 없음, 짝 표 없음")
    void reasons() {
        assertEquals(Reason.NO_GROUP, EditionFinder.find(new Candidate(620L, null, 2026, false, null), 1, List.of(),
                id -> CALENDAR).reason());
        assertEquals(Reason.YEAR_MISSING, find(doc(620L, null, false, null), doc(590L, 2025, false, null)).reason());
        Result noMatch = EditionFinder.find(Y2026, 1, List.of(Y2026, doc(590L, 2025, false, null)),
                id -> id == 620L ? CALENDAR : List.of(new Summary(1, "장학금", List.of("|구분|금액|", "|---|---|"))));
        assertEquals(Reason.NO_MATCH, noMatch.reason());
    }

    private static Result find(Candidate target, Candidate... others) {
        List<Candidate> group = new java.util.ArrayList<>(List.of(others));
        group.add(target);
        return EditionFinder.find(target, 1, group, id -> TABLES.getOrDefault(id, List.of()));
    }

    private static Candidate doc(Long id, Integer year, boolean primary, DocumentReviewStatus status) {
        return new Candidate(id, GROUP, year, primary, status);
    }
}

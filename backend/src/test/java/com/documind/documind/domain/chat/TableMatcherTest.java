package com.documind.documind.domain.chat;

import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse.Summary;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 다른 해 문서에서 같은 표 짝짓기 단위 테스트. 데이터는 지어낸 학교(가나대학)다.
 */
class TableMatcherTest {

    private static final String RESULT = "학과명 | 모집시기 | 전형명 | 모집 | 지원 | 경쟁";
    private static final String FEE = "계열 | 학과 | 등록금 | 납부 기한";

    @Test
    @DisplayName("머리글이 해마다 조금 바뀐 같은 표는 짝이고, 표 모양(raw, odl)이 달라도 짝이다")
    void pairsSimilarHeaders() {
        List<Summary> mine = List.of(table(1, "", RESULT));

        assertEquals(Optional.of(4), TableMatcher.match(mine, 1, List.of(table(4, "", "지원학과 | 모집시기 | 전형명 | 모집 | 지원 | 경쟁 | 예비"))));
        Summary raw = table(4, "", "|학과명|모집시기|전형명|모집|지원|경쟁|", "|---|---|---|---|---|---|");
        assertEquals(Optional.of(4), TableMatcher.match(mine, 1, List.of(raw)));
        // 구분 줄은 머리글이 아니다
        assertEquals(1.0, TableMatcher.headerOverlap(mine.get(0), raw));
    }

    @Test
    @DisplayName("두 문서에 표가 하나씩이어도 머리글이 다르면 짝이 아니다")
    void singleTablesWithDifferentHeadersAreNotPaired() {
        assertEquals(Optional.empty(), TableMatcher.match(List.of(table(1, "", RESULT)), 1, List.of(table(1, "", FEE))));
        assertEquals(Optional.empty(), TableMatcher.match(List.of(table(1, "")), 1, List.of(table(1, ""))));
        assertEquals(Optional.empty(), TableMatcher.match(List.of(table(1, "", RESULT)), 2, List.of(table(1, "", RESULT))));
        assertEquals(Optional.empty(), TableMatcher.match(List.of(table(1, "", RESULT)), 1, List.of()));
    }

    @Test
    @DisplayName("여러 표 가운데 머리글이 가장 많이 겹치는 표를 고르고, 같은 점수가 둘이면 정하지 않는다")
    void picksUniqueBest() {
        List<Summary> mine = List.of(table(1, "", RESULT), table(2, "", FEE));

        assertEquals(Optional.of(8), TableMatcher.match(mine, 1, List.of(table(7, "", FEE), table(8, "", RESULT + " | 예비"))));
        assertEquals(Optional.of(8), TableMatcher.match(mine, 1,
                List.of(table(7, "", "학과명 | 모집시기 | 전형명 | 정원"), table(8, "", RESULT))));
        assertEquals(Optional.empty(), TableMatcher.match(mine, 1, List.of(table(7, "", RESULT), table(8, "", RESULT))));
    }

    @Test
    @DisplayName("저쪽에서 봐도 첫째가 이 표일 때만 짝이다")
    void mustBeMutualBest() {
        // 저쪽 표 하나가 이쪽 표 2와 더 닮았다
        List<Summary> mine = List.of(table(1, "", "학과명 | 모집시기 | 전형명 | 정원 | 비고"), table(2, "", RESULT));
        List<Summary> theirs = List.of(table(9, "", RESULT));

        assertEquals(Optional.empty(), TableMatcher.match(mine, 1, theirs));
        assertEquals(Optional.of(9), TableMatcher.match(mine, 2, theirs));
        // 이쪽에 똑같은 머리글 표가 둘이면 어느 것의 짝인지 모른다
        assertEquals(Optional.empty(), TableMatcher.match(List.of(table(1, "", RESULT), table(2, "", RESULT)), 1, theirs));
    }

    @Test
    @DisplayName("머리글이 같은 표가 여럿이면 표 제목(연도와 차례 번호를 뺀 끝 제목)이 같은 것을 고른다")
    void titleNarrowsCandidates() {
        List<Summary> mine = List.of(table(1, "입시 결과 > 1. 2026학년도 수시", RESULT), table(2, "입시 결과 > 2. 2026학년도 정시", RESULT));
        List<Summary> theirs = List.of(table(3, "결과 > 가. 2025학년도 정시", RESULT), table(4, "결과 > 나. 2025학년도 수시", RESULT));

        assertEquals(Optional.of(4), TableMatcher.match(mine, 1, theirs));
        assertEquals(Optional.of(3), TableMatcher.match(mine, 2, theirs));
        // 제목이 같아도 머리글이 다르면 짝이 아니다
        assertEquals(Optional.empty(), TableMatcher.match(mine, 1, List.of(table(4, "결과 > 수시", FEE))));
    }

    private static Summary table(int number, String title, String... header) {
        return new Summary(number, title, List.of(header));
    }
}

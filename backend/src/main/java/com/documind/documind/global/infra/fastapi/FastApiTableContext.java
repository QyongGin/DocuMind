package com.documind.documind.global.infra.fastapi;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * AI 서버 GET /documents/{id}/table-context 응답의 표 하나(#345): 표 머리와 앞뒤 줄. 응답은 표마다 한 항목인 목록이다.
 *
 * @param tableNumber 표 번호
 * @param title       표 제목(머리 경로)
 * @param headRows    표 머리와 앞쪽 행 글(구분 줄 포함)
 * @param rowsTotal   표 행 수
 * @param header      짝 찾기용 머리 줄(표 목록 API의 header와 같은 값)
 * @param linesBefore 표 앞 줄(범례 후보)
 * @param linesAfter  표 뒤 줄(주석 후보)
 * @param repeats     같은 문서 다른 표의 같은 쪽에 똑같이 나오는 수
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FastApiTableContext(
        @JsonProperty("table_number") int tableNumber,
        String title,
        @JsonProperty("head_rows") List<String> headRows,
        @JsonProperty("rows_total") int rowsTotal,
        List<String> header,
        @JsonProperty("lines_before") List<Line> linesBefore,
        @JsonProperty("lines_after") List<Line> linesAfter,
        Repeats repeats
) {

    /**
     * 표 앞이나 뒤 줄 하나.
     *
     * @param n         원문 순서(1부터)
     * @param text      줄 글자
     * @param key       줄 비교 글자(AI 서버가 만든 값이 원본이다)
     * @param candidate 기호 규칙 주석 후보인지
     * @param source    후보를 낸 규칙(symbol_rule). 후보가 아니면 null
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Line(int n, String text, String key, boolean candidate, String source) {
    }

    /**
     * 줄 순서(글자) → 같은 쪽 다른 표에 똑같이 나온 수. 1 이상인 줄만 있다.
     *
     * @param before 표 앞 줄
     * @param after  표 뒤 줄
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Repeats(Map<String, Integer> before, Map<String, Integer> after) {
    }
}

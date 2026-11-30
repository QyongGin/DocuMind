package com.documind.documind.domain.chat;

import com.documind.documind.global.infra.fastapi.FastApiDocumentTableResponse;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 화면용 답에 붙는 표 하나(docs/project/챗봇-답변-형식.md §2 '표를 함께 보일 때').
 *
 * @param documentId    문서 번호
 * @param tableNumber   문서 안 표 번호
 * @param title         표 위에 보이는 제목(예: 2026학년도 지원/성적현황)
 * @param documentTitle 표가 든 문서의 제목(참고한 문서와 같은 글)
 * @param academicYear  학년도. 모르면 null
 * @param shape         줄 모양. raw(마크다운 표 줄) 또는 odl('가 | 나' 줄)
 * @param header        머리글 줄(raw는 구분 줄 포함)
 * @param lines         표 전체 줄(머리글 포함)
 * @param notes         표 아래 주석 줄
 * @param reference     이 표가 든 문서의 참고한 문서. 해 버튼으로 판을 바꾸면 화면이 이것으로 바꾼다
 * @param editions      같은 표의 해마다의 판(최근 해 먼저, 이 표 포함). 다른 해 판이 없으면 빈 목록
 */
public record AnswerTable(Long documentId, int tableNumber, String title, String documentTitle, Integer academicYear,
                          String shape, List<String> header, List<String> lines, List<String> notes,
                          ReferenceDocument reference, List<TableEdition> editions) {

    private static final String SECTION_SEPARATOR = " > ";
    // 제목 앞의 차례 번호('Ⅰ. ', '1. ', '가) '). 표 하나만 따로 보일 때는 뜻이 없다
    private static final Pattern OUTLINE_NUMBER = Pattern.compile("^(?:[Ⅰ-Ⅻ]+|\\d{1,2}|[가-하])[.)](?:\\s+|$)");

    /**
     * AI 서버가 준 표를 화면용 표로 바꾼다.
     *
     * @param ref       문서 번호와 표 번호
     * @param table     AI 서버가 준 표
     * @param reference 표가 든 문서의 참고한 문서
     * @param editions  같은 표의 해마다의 판
     * @return 화면용 표
     */
    static AnswerTable of(TableRef ref, FastApiDocumentTableResponse.Table table, ReferenceDocument reference,
                          List<TableEdition> editions) {
        return new AnswerTable(ref.documentId(), ref.tableNumber(),
                titleOf(table.title(), reference.title(), table.academicYear()), reference.title(),
                table.academicYear(), table.shape(), listOf(table.header()), listOf(table.lines()),
                listOf(table.notes()), reference, editions);
    }

    /**
     * 표 위에 보이는 제목을 만든다. 섹션 경로의 끝 제목(없으면 문서 제목)에 학년도가 없으면 앞에 붙인다.
     *
     * @param sectionPath   섹션 경로('1장 &gt; 1절'). 없으면 빈 글이나 null
     * @param documentTitle 문서 제목
     * @param academicYear  학년도. 모르면 null
     * @return 표 제목
     */
    static String titleOf(String sectionPath, String documentTitle, Integer academicYear) {
        String section = sectionOf(sectionPath);
        String title = section.isBlank() ? documentTitle : section;
        if (academicYear == null || title.contains(academicYear.toString())) {
            return title;
        }
        return academicYear + "학년도 " + title;
    }

    /**
     * 섹션 경로의 끝 제목에서 차례 번호를 뗀다.
     *
     * @param sectionPath 섹션 경로. 없으면 빈 글이나 null
     * @return 끝 제목. 없으면 빈 글
     */
    static String sectionOf(String sectionPath) {
        String path = sectionPath == null ? "" : sectionPath.strip();
        int separator = path.lastIndexOf(SECTION_SEPARATOR);
        String last = separator < 0 ? path : path.substring(separator + SECTION_SEPARATOR.length());
        return OUTLINE_NUMBER.matcher(last.strip()).replaceFirst("");
    }

    private static List<String> listOf(List<String> values) {
        return values == null ? List.of() : List.copyOf(values);
    }
}

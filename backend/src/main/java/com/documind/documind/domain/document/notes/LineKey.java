package com.documind.documind.domain.document.notes;

import java.util.regex.Pattern;

/**
 * 줄 비교 글자(line key): 줄에서 줄바꿈 표시({@code <br>}), 공백류, NUL을 모두 지운 글자다.
 * 주석 대장 줄과 원문 줄은 이 글자가 같으면 같은 줄이다.
 *
 * <p>AI 서버 {@code table_numbering._squash}와 같은 결과를 낸다. AI 서버가 준 줄의 {@code key}가 원본이고,
 * 이 함수는 DB에 저장한 대장 줄({@code table_notes.line_text})을 그 {@code key}와 견줄 때만 쓴다.</p>
 */
public final class LineKey {

    // Python re의 \s(str 패턴)와 같은 글자: Java의 유니코드 \s(White_Space)에 Python이 공백으로 보는 U+001C~U+001F를 더한다.
    // Java \s는 기본이 ASCII뿐이라 UNICODE_CHARACTER_CLASS가 없으면 전각 공백, NBSP가 남는다
    private static final String SPACE = "[\\s\\x{1C}-\\x{1F}]";
    private static final Pattern BREAK = Pattern.compile("<br" + SPACE + "*/?>",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern SPACES = Pattern.compile(SPACE + "+", Pattern.UNICODE_CHARACTER_CLASS);

    private LineKey() {
    }

    /**
     * 줄 비교 글자를 만든다. NUL을 먼저 지우고, {@code <br>}을 지운 뒤, 공백류를 지운다(AI 서버와 같은 순서).
     *
     * @param text 줄 글자. null이면 빈 글자로 본다
     * @return 줄 비교 글자
     */
    public static String of(String text) {
        if (text == null) {
            return "";
        }
        String withoutNul = text.replace("\u0000", "");
        String withoutBreaks = BREAK.matcher(withoutNul).replaceAll("");
        return SPACES.matcher(withoutBreaks).replaceAll("");
    }
}

package com.documind.documind.domain.document.notes;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 줄 비교 글자 단위 테스트. 기대값은 AI 서버 {@code table_numbering._squash}가 낸 값이다.
 */
class LineKeyTest {

    // Python re의 \s가 맞는 글자 전부(python3: [c for c in range(0x110000) if re.fullmatch(r'\s', chr(c))]).
    // 모두 BMP 안에 있다
    private static final List<Integer> PYTHON_WHITESPACE = List.of(
            0x9, 0xa, 0xb, 0xc, 0xd, 0x1c, 0x1d, 0x1e, 0x1f, 0x20, 0x85, 0xa0, 0x1680,
            0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006, 0x2007, 0x2008, 0x2009, 0x200a,
            0x2028, 0x2029, 0x202f, 0x205f, 0x3000);

    @Test
    @DisplayName("AI 서버 table-context 응답의 text → key 짝과 같다")
    void matchesAiServerKeys() {
        assertEquals("※회원은3월기준", LineKey.of("※ 회원은 3월 기준"));
        assertEquals("※문의:학생지원팀", LineKey.of("※ 문의: 학생지원팀"));
        assertEquals("가입신청은학생회관2층에서받습니다.", LineKey.of("가입 신청은 학생회관 2층에서 받습니다."));
        assertEquals("##동아리현황", LineKey.of("## 동아리 현황"));
        assertEquals("아래표를참고하세요.", LineKey.of("아래 표를 참고하세요."));
    }

    @Test
    @DisplayName("<br> 모양 셋, NUL, 줄바꿈, 탭을 지운다")
    void removesBreaksNulAndAsciiSpace() {
        assertEquals("※장학금은학기마다신청", LineKey.of("※ 장학금은<br>학기마다<BR/>신청<br />"));
        assertEquals("가나대학", LineKey.of("가\u0000나\n대\t학\r\n"));
        assertEquals("<br", LineKey.of("<br"));
    }

    @Test
    @DisplayName("전각 공백(U+3000)과 NBSP(U+00A0)를 지운다")
    void removesUnicodeSpaces() {
        assertEquals("※등록금납부기간", LineKey.of("※　등록금 납부　기간"));
        assertEquals("가나", LineKey.of("가  나"));
    }

    @Test
    @DisplayName("BMP 전체에서 지우는 글자가 Python \\s와 정확히 같다")
    void sameWhitespaceSetAsPython() {
        Set<Integer> removed = new HashSet<>();
        for (int codePoint = 0; codePoint <= 0xFFFF; codePoint++) {
            if (Character.isSurrogate((char) codePoint) || codePoint == 0) {
                continue;
            }
            String text = "가" + (char) codePoint + "나";
            if (LineKey.of(text).equals("가나")) {
                removed.add(codePoint);
            }
        }

        assertEquals(new HashSet<>(PYTHON_WHITESPACE), removed);
    }

    @Test
    @DisplayName("null은 빈 글자다")
    void nullIsEmpty() {
        assertEquals("", LineKey.of(null));
    }
}

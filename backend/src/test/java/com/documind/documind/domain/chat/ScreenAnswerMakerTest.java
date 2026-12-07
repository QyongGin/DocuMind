package com.documind.documind.domain.chat;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentOrigin;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 화면용 답 변환 단위 테스트(ADR-0050·0051). 경우별 모양은 docs/project/챗봇-답변-형식.md §2와 같다. 예시는 지어낸 가나대학이다.
 */
class ScreenAnswerMakerTest {

    private static final String REFUSAL = "학교 홈페이지 안내에서 찾지 못했습니다.";
    private static final RefusalGuidance GUIDANCE = new RefusalGuidance(
            "학과, 학년도, 학기를 넣어 다시 질문하기", "교내 전화번호 안내", "https://www.ganada.ac.kr/phone");

    private static final String POINTER = "아래 표에서 확인하세요.";

    private final DocumentRepository documentRepository = mock(DocumentRepository.class);
    private final ScreenAnswerMaker maker = new ScreenAnswerMaker(documentRepository, REFUSAL,
            GUIDANCE.retryHint(), GUIDANCE.contactLabel(), GUIDANCE.contactUrl(), POINTER);

    @Test
    @DisplayName("답이 있을 때: 출처 번호를 지우고 그 근거로 참고한 문서를 만든다")
    void answered() {
        Document notice = document(1L, "https://www.ganada.ac.kr/bbs/11/1", LocalDate.of(2026, 8, 10),
                new DocumentOrigin("www", "학교", "학사(11)", "2026학년도 2학기 휴학 신청 안내", null, null));
        given(notice);

        ScreenAnswer screen = maker.make("""
                2026학년도 2학기 휴학 신청 기간은 2026. 8. 18.(화) ~ 8. 29.(토)입니다. 문의는 학사지원팀(02-000-0000)으로 하시면 됩니다.

                [출처 1]""", sources(1L));

        assertEquals("2026학년도 2학기 휴학 신청 기간은 2026. 8. 18.(화) ~ 8. 29.(토)입니다. 문의는 학사지원팀(02-000-0000)으로 하시면 됩니다.",
                screen.text());
        assertEquals(List.of(new ReferenceDocument("학교 홈페이지", "학사 공지", "2026학년도 2학기 휴학 신청 안내",
                "https://www.ganada.ac.kr/bbs/11/1", List.of(), "2026-08-10")), screen.references());
        assertNull(screen.guidance());
        assertEquals(List.of(1), screen.citedSources());
        assertFalse(screen.workingLinesRemoved());
    }

    @Test
    @DisplayName("일부만 없을 때와 답이 없고 문의처가 있을 때: 거절 문장이 들어 있어도 안내를 붙이지 않고 참고한 문서를 보인다")
    void partialAndRefusalWithContact() {
        given(document(2L, "https://www.ganada.ac.kr/bbs/18/2", null,
                new DocumentOrigin("www", "학교", "장학(17)", "가나장학금 신청 안내", null, null)));

        ScreenAnswer partial = maker.make("통학버스는 20분 앞당겨 운행됩니다. 버스 요금은 " + REFUSAL + "\n\n[출처 2]",
                sources(9L, 2L));
        ScreenAnswer contact = maker.make(REFUSAL + " 장학팀(02-000-0001)으로 문의하시기 바랍니다.\n\n[출처 2]",
                sources(9L, 2L));

        assertNull(partial.guidance());
        assertEquals("장학 공지", partial.references().get(0).board());
        assertNull(contact.guidance());
        assertEquals("가나장학금 신청 안내", contact.references().get(0).title());
    }

    @Test
    @DisplayName("답이 없을 때: 거절 문장만 있으면(출처 번호가 붙어도) 정해 둔 안내를 붙이고 참고한 문서는 보이지 않는다")
    void refusalOnly() {
        given(document(1L, "https://www.ganada.ac.kr/bbs/11/1", null, DocumentOrigin.EMPTY));

        for (String raw : List.of(REFUSAL, REFUSAL + "\n\n[출처 1]", "  " + REFUSAL + " [출처 1]\n")) {
            ScreenAnswer screen = maker.make(raw, sources(1L));
            assertEquals(REFUSAL, screen.text());
            assertEquals(GUIDANCE, screen.guidance());
            assertEquals(List.of(), screen.references());
        }
    }

    @Test
    @DisplayName("둥근 괄호 인용: 대괄호 인용과 같이 읽어 글자를 지우고 참고한 문서와 표를 붙인다")
    void roundBracketCitation() {
        given(document(1L, "https://www.ganada.ac.kr/bbs/11/1", null, DocumentOrigin.EMPTY),
                document(2L, "https://www.ganada.ac.kr/bbs/11/2", null, DocumentOrigin.EMPTY),
                document(3L, "https://www.ganada.ac.kr/bbs/11/3", null, DocumentOrigin.EMPTY));
        List<Map<String, Object>> sources = List.of(
                Map.of("document_id", "1"), Map.of("document_id", "2", "table_numbers", List.of(4)),
                Map.of("document_id", "3"));

        ScreenAnswer table = maker.make(POINTER + " (출처 2)", sources);
        assertEquals(POINTER, table.text());
        assertEquals(List.of(2), table.citedSources());
        assertEquals(List.of(2L), table.citedDocumentIds());
        assertEquals(List.of(new TableRef(2L, 4)), table.tableRefs());

        ScreenAnswer list = maker.make("- 가나학과 (출처 2, 출처 3)\n- 다라학과(출처 1, 3)\n- 마바학과 [출처 3]", sources);
        assertEquals("- 가나학과\n- 다라학과\n- 마바학과", list.text());
        assertEquals(List.of(2, 3, 1), list.citedSources());
    }

    @Test
    @DisplayName("인용이 아닌 괄호 글과 짝이 다른 괄호는 그대로 둔다")
    void otherBracketsAreNotCitations() {
        for (String text : List.of("가나대학 누리집(출처: 입학처)에서 확인합니다.", "문의는 학사지원팀(02-000-0000)입니다.",
                "휴학 신청서 (출처 1] 참고", "휴학 신청서 [출처 1) 참고")) {
            ScreenAnswer screen = maker.make(text, sources(1L));
            assertEquals(text, screen.text());
            assertEquals(List.of(), screen.citedSources());
        }
    }

    @Test
    @DisplayName("문장 맨 앞 인용에 붙은 '에 따르면', '에 의하면'까지 지우고 문단은 지킨다")
    void leadingCitationPhrase() {
        Map<String, String> expected = Map.of(
                "휴학할 수 있습니다.\n\n[출처 1]에 따르면, 신청은 8월입니다.", "휴학할 수 있습니다.\n\n신청은 8월입니다.",
                "휴학할 수 있습니다. (출처 1)에 의하면 신청은 8월입니다.", "휴학할 수 있습니다. 신청은 8월입니다.",
                "[출처 1]에 따르면, 신청은 8월입니다.", "신청은 8월입니다.",
                "또한, [출처 1]에 따르면 신청은 8월입니다.", "또한, 신청은 8월입니다.",
                "안내:\n- [출처 1]에 따르면, 신청은 8월입니다.", "안내:\n- 신청은 8월입니다.");
        expected.forEach((raw, text) -> {
            ScreenAnswer screen = maker.make(raw, sources(1L));
            assertEquals(text, screen.text());
            assertEquals(List.of(1), screen.citedSources());
        });
    }

    @Test
    @DisplayName("인용 앞에 낱말이 있거나 인용과 떨어진 '에 따르면'은 지우지 않는다")
    void phraseBelongingToWordIsKept() {
        assertEquals("가나대학 학칙에 따르면, 휴학은 2년입니다.",
                maker.make("가나대학 학칙 [출처 1]에 따르면, 휴학은 2년입니다.", sources(1L)).text());
        assertEquals("학칙에 따르면 휴학은 2년입니다.",
                maker.make("학칙에 따르면 휴학은 2년입니다.\n\n[출처 1]", sources(1L)).text());
        // 문장 맨 앞이어도 뜻이 든 말은 지우지 않는다
        assertTrue(maker.make("또한, [출처 1]에 해당하면 감면됩니다.", sources(1L)).text().contains("해당하면 감면됩니다."));
        assertEquals("요건에 해당하면 감면됩니다.", maker.make("요건[출처 1]에 해당하면 감면됩니다.", sources(1L)).text());
    }

    @Test
    @DisplayName("확인 줄로 시작하는 답 세 모양: 결론 줄머리 뒤의 글만 보이고, 확인 줄을 뗐다고 남긴다")
    void workingLinesRemovedForThreeShapes() {
        given(document(2L, "https://www.ganada.ac.kr/bbs/11/2", null,
                new DocumentOrigin("www", "학교", "학사(11)", "2026학년도 학과별 모집 정원", null, null)));

        ScreenAnswer rows = maker.make("""
                확인한 행:
                - 가나학과: 40명
                - 다라학과: 35명
                - 마바학과: 20명 (해당 없음)
                결론: 정원이 30명을 넘는 학과는 가나학과와 다라학과입니다.

                [출처 2]""", sources(9L, 2L));
        ScreenAnswer passage = maker.make("""
                근거 글: 휴학 중인 학생은 신청할 수 없다.
                결론: 휴학 중에는 신청할 수 없습니다.

                [출처 2]""", sources(9L, 2L));
        ScreenAnswer table = maker.make("""

                고른 표: 2026학년도 → [학사일정] 2026학년도 수강신청 일정 [출처 2]
                결론: 2026학년도 수강신청은 2월 10일부터입니다.""", sources(9L, 2L));

        assertEquals("정원이 30명을 넘는 학과는 가나학과와 다라학과입니다.", rows.text());
        assertEquals("휴학 중에는 신청할 수 없습니다.", passage.text());
        assertEquals("2026학년도 수강신청은 2월 10일부터입니다.", table.text());
        for (ScreenAnswer screen : List.of(rows, passage, table)) {
            assertTrue(screen.workingLinesRemoved());
            assertEquals("2026학년도 학과별 모집 정원", screen.references().get(0).title());
        }
        // '고른 표:' 줄에만 있던 출처 번호도 참고한 문서에 들어간다
        assertEquals(List.of(2), table.citedSources());
    }

    @Test
    @DisplayName("확인 줄로 시작했는데 결론 줄이 없거나 결론이 비었으면 원문(출처 번호만 지운 것)을 그대로 보인다")
    void workingLinesWithoutConclusionShowRaw() {
        ScreenAnswer noConclusion = maker.make("확인한 행:\n- 가나학과: 40명\n- 다라학과: 35명\n\n[출처 1]", sources());
        ScreenAnswer emptyConclusion = maker.make("근거 글: 휴학 중인 학생은 신청할 수 없다.\n결론: [출처 1]", sources());

        assertEquals("확인한 행:\n- 가나학과: 40명\n- 다라학과: 35명", noConclusion.text());
        assertEquals("근거 글: 휴학 중인 학생은 신청할 수 없다.\n결론:", emptyConclusion.text());
        assertFalse(noConclusion.workingLinesRemoved());
        assertFalse(emptyConclusion.workingLinesRemoved());
    }

    @Test
    @DisplayName("확인 줄 뒤의 결론이 거절 문장뿐이면 정해 둔 안내를 붙이고 참고한 문서를 보이지 않는다")
    void workingLinesWithRefusalConclusion() {
        given(document(1L, "https://www.ganada.ac.kr/bbs/11/1", null, DocumentOrigin.EMPTY));

        ScreenAnswer screen = maker.make("고른 표: 2025학년도 → [학사일정] 2025학년도 수강신청 일정 [출처 1]\n결론: "
                + REFUSAL, sources(1L));

        assertEquals(REFUSAL, screen.text());
        assertEquals(GUIDANCE, screen.guidance());
        assertEquals(List.of(), screen.references());
        assertTrue(screen.refusedOnly());
    }

    @Test
    @DisplayName("확인 줄 머리로 시작하지 않는 답은 '결론:'이 들어 있어도 지금과 같다")
    void answersWithoutWorkingHeaderUnchanged() {
        for (String raw : List.of(
                "결론: 휴학은 8월까지입니다.\n\n[출처 1]",
                "가나학과 정원은 40명입니다.\n결론: 다라학과보다 많습니다.",
                "확인 결과 가나학과 정원은 40명입니다.\n결론: 다라학과보다 많습니다.",
                "검토한 결과 근거 글: 없음\n결론: 확인 필요")) {
            ScreenAnswer screen = maker.make(raw, sources());
            assertEquals(raw.replace("\n\n[출처 1]", ""), screen.text());
            assertFalse(screen.workingLinesRemoved());
        }
    }

    @Test
    @DisplayName("첨부 파일은 게시글로 연결하고, 같은 게시글의 첨부 여럿은 한 번만 보이며 파일 이름을 합친다")
    void attachmentsLinkToTheirPost() {
        DocumentOrigin form = new DocumentOrigin("www", "학교", "정보목록(32)·학사규정", "수강신청서.hwp",
                "수강신청 안내", "https://www.ganada.ac.kr/bbs/32/7");
        DocumentOrigin guide = new DocumentOrigin("www", "학교", "정보목록(32)·학사규정", "수강 편람.pdf",
                "수강신청 안내", "https://www.ganada.ac.kr/bbs/32/7");
        given(document(1L, "https://www.ganada.ac.kr/bbs/32/7/download/1", null, form),
                document(2L, "https://www.ganada.ac.kr/bbs/32/7/download/2", null, guide));

        ScreenAnswer screen = maker.make("수강신청은 학사 시스템에서 합니다. [출처 1, 2]", sources(1L, 2L));

        assertEquals(List.of(new ReferenceDocument("학교 홈페이지", "학사규정", "수강신청 안내",
                "https://www.ganada.ac.kr/bbs/32/7", List.of("수강신청서.hwp", "수강 편람.pdf"), null)), screen.references());
        assertEquals("수강신청은 학사 시스템에서 합니다.", screen.text());
    }

    @Test
    @DisplayName("꺾쇠 친 링크를 풀고, 범위 밖 출처 번호와 지운 문서는 참고한 문서에서 뺀다")
    void linksAndInvalidCitations() {
        Document deleted = document(1L, "https://www.ganada.ac.kr/bbs/11/1", null, DocumentOrigin.EMPTY);
        ReflectionTestUtils.setField(deleted, "isActive", false);
        given(deleted);

        ScreenAnswer screen = maker.make("신청은 <https://forms.ganada.ac.kr/a>에서 합니다. [출처 1] [출처 9]", sources(1L));

        assertEquals("신청은 https://forms.ganada.ac.kr/a에서 합니다.", screen.text());
        assertEquals(List.of(), screen.references());
        assertEquals(List.of(1, 9), screen.citedSources());
    }

    @Test
    @DisplayName("게시판 이름: 번호를 빼고 '공지'를 붙이되, 이미 '공지'로 끝나거나 분류가 붙은 게시판은 그대로 쓴다")
    void boardLabels() {
        assertEquals("학사 공지", ScreenAnswerMaker.boardLabel("학사(11)"));
        assertEquals("입학 공지", ScreenAnswerMaker.boardLabel("입학 공지(9)"));
        assertEquals("학사규정", ScreenAnswerMaker.boardLabel("정보목록(32)·학사규정"));
        assertNull(ScreenAnswerMaker.boardLabel(null));
        assertEquals("가나소프트웨어학과 홈페이지", ScreenAnswerMaker.siteLabel("가나소프트웨어학과"));
    }

    @Test
    @DisplayName("답 속 링크: 끝은 한글·괄호 앞에서 끊고 끝의 문장부호는 빼며, 자리는 답 글과 맞는다")
    void answerLinks() {
        String raw = "신청은 https://www.ganada.ac.kr/form이며, 결과는 (https://www.ganada.ac.kr/result)에서 봅니다. "
                + "목록은 <https://www.ganada.ac.kr/list.do?bbs=11&page=2>를 보시고 자세한 안내는 https://www.ganada.ac.kr/bbs/11/1."
                + "\n\n[출처 1]";

        ScreenAnswer answer = maker.make(raw, sources());

        assertEquals(List.of("https://www.ganada.ac.kr/form", "https://www.ganada.ac.kr/result",
                        "https://www.ganada.ac.kr/list.do?bbs=11&page=2", "https://www.ganada.ac.kr/bbs/11/1"),
                answer.links().stream().map(AnswerLink::url).toList());
        // 화면은 답 글의 [start, end) 자리를 링크로 바꾼다
        answer.links().forEach(link -> assertEquals(link.url(), answer.text().substring(link.start(), link.end())));
        assertEquals(List.of(), ScreenAnswerMaker.findLinks("주소가 없는 답입니다. https:// 만 있습니다."));
    }

    @Test
    @DisplayName("보여 줄 표: 답이 인용한 출처에 든 표를 인용한 순서대로 고른다(인용하지 않은 출처의 표는 고르지 않는다)")
    void tableRefsFollowCitations() {
        given(post(1L, "2027학년도 등록금 안내"), post(2L, "2027학년도 모집요강"), post(3L, "장학금 안내"));
        List<Map<String, Object>> sources = List.of(tableSource(1L, 4), tableSource(2L, 7), tableSource(3L, 1));

        ScreenAnswer screen = maker.make("아래 표에서 확인하세요.\n\n[출처 2, 1]", sources);

        assertEquals(List.of(new TableRef(2L, 7), new TableRef(1L, 4)),
                screen.tableRefs());
    }

    @Test
    @DisplayName("보여 줄 표: 표가 없는 출처만 인용했거나, 인용이 없거나, 범위 밖 번호이거나, 표 번호 칸이 없는 옛 기록이면 없다")
    void noTableRefs() {
        given(post(1L, "휴학 안내"), post(2L, "2027학년도 모집요강"));
        List<Map<String, Object>> sources = List.of(tableSource(1L), tableSource(2L, 7));

        assertEquals(List.of(), maker.make(POINTER + " [출처 1]", sources).tableRefs());
        assertEquals(List.of(), maker.make(POINTER, sources).tableRefs());
        assertEquals(List.of(), maker.make(POINTER + " [출처 9]", sources).tableRefs());
        assertEquals(List.of(), maker.make("아래 표에서 확인하세요. [출처 2]", sources(1L, 2L)).tableRefs());
        assertEquals(List.of(), maker.make("아래 표에서 확인하세요. [출처 1]", null).tableRefs());
    }

    @Test
    @DisplayName("보여 줄 표: 거절 문장만 있는 답은 표가 든 출처를 인용해도 없고, 일부만 없는 답은 있다")
    void tableRefsOfRefusal() {
        given(post(1L, "2027학년도 모집요강"));
        List<Map<String, Object>> sources = List.of(tableSource(1L, 7));

        assertEquals(List.of(), maker.make(REFUSAL + "\n\n[출처 1]", sources).tableRefs());
        assertEquals(1, maker.make("정원은 " + POINTER + " 경쟁률은 " + REFUSAL + "\n\n[출처 1]", sources).tableRefs().size());
    }

    @Test
    @DisplayName("보여 줄 표: 표 블록을 인용하면 표 안내 문장이 없어도 붙인다(값을 글로 답한 답, 확인 줄이 있는 답)")
    void tableRefsWithoutPointerSentence() {
        given(post(1L, "2027학년도 모집요강"));
        List<Map<String, Object>> sources = List.of(tableSource(1L, 7));

        for (String answer : List.of(
                "가나학과의 모집 인원은 40명입니다.",
                "모집 인원은 표에서 확인할 수 있습니다.",
                "고른 표: 아래 표에서 확인하세요.\n결론: 가나학과의 모집 인원은 40명입니다.")) {
            ScreenAnswer screen = maker.make(answer + "\n\n[출처 1]", sources);
            assertEquals(List.of(new TableRef(1L, 7)), screen.tableRefs(), answer);
        }
        // 답 글은 모델이 쓴 그대로 둔다(표 안내 문장으로 바꾸지 않는다)
        assertEquals("가나학과의 모집 인원은 40명입니다.",
                maker.make("가나학과의 모집 인원은 40명입니다. [출처 1]", sources).text());
    }

    @Test
    @DisplayName("보여 줄 표: 표 안내 문장이 있는 답은 전과 같다. 뒤에 안내 글이 이어지거나 공백, 마침표가 달라도 같다")
    void tableRefsWithPointerSentence() {
        given(post(1L, "2027학년도 모집요강"));
        List<Map<String, Object>> sources = List.of(tableSource(1L, 7));

        for (String answer : List.of(
                POINTER,
                "2027학년도 경쟁률은 아래 표에서 확인하세요. 문의는 입학팀(02-000-0002)으로 하시면 됩니다.",
                "아래  표에서\n확인하세요",
                "확인한 행:\n- 가나학과: 40명\n결론: 아래 표에서 확인하세요.")) {
            assertEquals(List.of(new TableRef(1L, 7)), maker.make(answer + "\n\n[출처 1]", sources).tableRefs(), answer);
        }
    }

    @Test
    @DisplayName("보여 줄 표: 글 블록만 인용했거나 인용이 없으면 표 안내 문장이 있어도 없어도 붙이지 않는다")
    void noTableRefsForTextBlocks() {
        given(post(1L, "휴학 안내"), post(2L, "2027학년도 모집요강"));
        List<Map<String, Object>> sources = List.of(tableSource(1L), tableSource(2L, 7));

        assertEquals(List.of(), maker.make("휴학은 8월 29일까지입니다. [출처 1]", sources).tableRefs());
        assertEquals(List.of(), maker.make("가나학과의 모집 인원은 40명입니다.", sources).tableRefs());
        assertEquals(List.of(), maker.make(POINTER, sources).tableRefs());
    }

    @Test
    @DisplayName("보여 줄 표: 표 블록과 글 블록을 함께 인용하면 표 블록의 표만 붙인다")
    void tableRefsOnlyFromTableBlocks() {
        given(post(1L, "휴학 안내"), post(2L, "2027학년도 모집요강"), post(3L, "2027학년도 등록금 안내"));
        List<Map<String, Object>> sources = List.of(tableSource(1L), tableSource(2L, 7), tableSource(3L, 4));

        ScreenAnswer screen = maker.make("휴학은 8월까지이고 [출처 1] 모집 인원은 40명입니다. [출처 2]", sources);

        assertEquals(List.of(new TableRef(2L, 7)), screen.tableRefs());
        assertEquals(List.of(1L, 2L), screen.citedDocumentIds());
    }

    @Test
    @DisplayName("보여 줄 표: 같은 표는 한 번만, 다른 문서의 같은 번호는 따로 센다")
    void tableRefsAreDistinct() {
        given(post(1L, "모집요강"), post(2L, "등록금 안내"));
        // 저장한 JSON에는 숫자가 Long으로 올 수도 있다
        Map<String, Object> second = Map.of("document_id", 1, "table_numbers", List.of(7L, 8));
        List<Map<String, Object>> sources = List.of(tableSource(1L, 7), second, tableSource(2L, 7));

        ScreenAnswer twice = maker.make(POINTER + " [출처 1] [출처 1] [출처 2]", sources);
        ScreenAnswer otherDocument = maker.make(POINTER + " [출처 1, 3, 2]", sources);

        assertEquals(List.of(7, 8), twice.tableRefs().stream().map(TableRef::tableNumber).toList());
        assertEquals(List.of(1L, 2L, 1L), otherDocument.tableRefs().stream().map(TableRef::documentId).toList());
    }

    @Test
    @DisplayName("보여 줄 표: 지운 문서의 표는 고르지 않는다")
    void tableRefsSkipDeletedDocuments() {
        Document deleted = post(1L, "지운 모집요강");
        ReflectionTestUtils.setField(deleted, "isActive", false);
        given(deleted, post(2L, "모집요강"));

        ScreenAnswer screen = maker.make(POINTER + " [출처 1, 2]", List.of(tableSource(1L, 3), tableSource(2L, 7)));

        assertEquals(List.of(new TableRef(2L, 7)), screen.tableRefs());
        assertEquals(List.of(2L), screen.citedDocumentIds());
    }

    @Test
    @DisplayName("참고한 문서: 다른 해 판을 보였으면 그 판의 문서로 바꾸고, 인용한 문서의 다른 표도 보였으면 그 문서를 남긴다")
    void referencesFollowShownEdition() {
        given(post(1L, "2025 모집요강"), post(2L, "휴학 안내"), post(3L, "2026 모집요강"));
        ScreenAnswer screen = maker.make(POINTER + " [출처 1, 2]", List.of(tableSource(1L, 7), tableSource(2L)));

        assertEquals(List.of("2025 모집요강", "휴학 안내"), titles(maker.references(screen, AnswerTables.EMPTY)));
        assertEquals(List.of("2026 모집요강", "휴학 안내"),
                titles(maker.references(screen, new AnswerTables(List.of(table(3L)), List.of(), Map.of(1L, 3L)))));
        assertEquals(List.of("2026 모집요강", "2025 모집요강", "휴학 안내"),
                titles(maker.references(screen, new AnswerTables(List.of(table(3L), table(1L)), List.of(), Map.of(1L, 3L)))));
    }

    private static List<String> titles(List<ReferenceDocument> references) {
        return references.stream().map(ReferenceDocument::title).toList();
    }

    private static AnswerTable table(Long documentId) {
        return new AnswerTable(documentId, 1, "표", "문서", 2026, "raw", List.of(), List.of(), List.of(), null, List.of());
    }

    @Test
    @DisplayName("표 안내 + 붙일 표 있음: 표 안내 문장과 표를 그대로 보인다")
    void pointerWithTableStays() {
        given(post(1L, "2027학년도 모집요강"));

        ScreenAnswer screen = maker.make(POINTER + "\n\n[출처 1]", List.of(tableSource(1L, 7)));

        assertEquals(POINTER, screen.text());
        assertEquals(List.of(new TableRef(1L, 7)), screen.tableRefs());
        assertEquals(1, screen.references().size());
        assertNull(screen.guidance());
        assertFalse(screen.pointerWithoutTable());
    }

    @Test
    @DisplayName("표 안내 + 붙일 표 없음: 글 블록 인용, 출처 번호 없음, 범위 밖 번호, 표 번호 칸 없음이면 거절 문장만 있는 답으로 바꾼다")
    void pointerWithoutTableBecomesRefusal() {
        given(post(1L, "휴학 안내"), post(2L, "2027학년도 모집요강"));
        List<Map<String, Object>> sources = List.of(tableSource(1L), tableSource(2L, 7));

        for (ScreenAnswer screen : List.of(
                maker.make(POINTER + "\n\n[출처 1]", sources),
                maker.make(POINTER, sources),
                maker.make(POINTER + "\n\n[출처 9]", sources),
                maker.make(POINTER + "\n\n[출처 2]", sources(1L, 2L)),
                maker.make("2027학년도 경쟁률은 아래  표에서 확인하세요 문의는 입학팀(02-000-0002)으로 하시면 됩니다. [출처 1]", sources),
                maker.make("확인한 행:\n- 가나학과: 40명\n결론: 아래 표에서 확인하세요.\n\n[출처 1]", sources))) {
            assertEquals(REFUSAL, screen.text());
            assertEquals(GUIDANCE, screen.guidance());
            assertEquals(List.of(), screen.references());
            assertEquals(List.of(), screen.tableRefs());
            assertEquals(List.of(), screen.citedDocumentIds());
            assertTrue(screen.refusedOnly());
            assertTrue(screen.pointerWithoutTable());
        }
    }

    @Test
    @DisplayName("표 안내 + 붙일 표 없음: 표 안내 문장 설정이 비어 있으면 바꾸지 않는다")
    void pointerWithoutTableKeptWhenSettingBlank() {
        given(post(1L, "휴학 안내"));
        ScreenAnswerMaker withoutPointer = new ScreenAnswerMaker(documentRepository, REFUSAL,
                GUIDANCE.retryHint(), GUIDANCE.contactLabel(), GUIDANCE.contactUrl(), " ");

        ScreenAnswer screen = withoutPointer.make(POINTER + "\n\n[출처 1]", List.of(tableSource(1L)));

        assertEquals(POINTER, screen.text());
        assertNull(screen.guidance());
        assertFalse(screen.pointerWithoutTable());
    }

    @Test
    @DisplayName("글 답: 표 안내 문장이 없으면 표가 없어도 그대로 보인다")
    void textAnswerStays() {
        given(post(1L, "휴학 안내"));
        List<Map<String, Object>> sources = List.of(tableSource(1L));

        for (String answer : List.of("휴학 신청은 8월 29일까지입니다.", "모집 인원은 표에서 확인할 수 있습니다.")) {
            ScreenAnswer screen = maker.make(answer + " [출처 1]", sources);
            assertEquals(answer, screen.text());
            assertEquals(1, screen.references().size());
            assertNull(screen.guidance());
            assertFalse(screen.pointerWithoutTable());
        }
    }

    @Test
    @DisplayName("원래 거절: 거절 문장만 있는 답은 전과 같고 표 안내를 바꾼 답으로 세지 않는다")
    void refusalStays() {
        given(post(1L, "휴학 안내"));

        ScreenAnswer screen = maker.make(REFUSAL + "\n\n[출처 1]", List.of(tableSource(1L)));

        assertEquals(REFUSAL, screen.text());
        assertEquals(GUIDANCE, screen.guidance());
        assertEquals(List.of(), screen.references());
        assertTrue(screen.refusedOnly());
        assertFalse(screen.pointerWithoutTable());
    }

    private static Document post(Long id, String title) {
        return document(id, "https://www.ganada.ac.kr/bbs/11/" + id, null,
                new DocumentOrigin("www", "학교", "학사(11)", title, null, null));
    }

    private static Map<String, Object> tableSource(Long documentId, Integer... tableNumbers) {
        return Map.of("document_id", String.valueOf(documentId), "table_numbers", List.of(tableNumbers));
    }

    private void given(Document... documents) {
        when(documentRepository.findAllById(any())).thenAnswer(invocation -> {
            Collection<?> ids = invocation.getArgument(0);
            return List.of(documents).stream().filter(document -> ids.contains(document.getId())).toList();
        });
    }

    private static Document document(Long id, String url, LocalDate postedAt, DocumentOrigin origin) {
        Document document = Document.create(null, null, "f-" + id, "원래이름-" + id + ".pdf", 10L, "application/pdf",
                new DocumentSource("www/" + id, url, postedAt, null), null);
        ReflectionTestUtils.setField(document, "id", id);
        document.applyOrigin(origin);
        return document;
    }

    // N번째 출처가 근거 블록 [출처 N]이다
    private static List<Map<String, Object>> sources(Long... documentIds) {
        return List.of(documentIds).stream().map(id -> Map.<String, Object>of("document_id", String.valueOf(id))).toList();
    }
}

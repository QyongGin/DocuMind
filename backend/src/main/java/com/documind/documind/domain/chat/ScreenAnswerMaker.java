package com.documind.documind.domain.chat;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentOrigin;
import com.documind.documind.domain.document.DocumentRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 모델 원문 답을 사용자 화면의 답으로 바꾼다(ADR-0050·0051, docs/project/챗봇-답변-형식.md §3).
 *
 * <p>출처 번호({@code [출처 N]}, {@code (출처 N)})를 지우고, 답이 쓴 근거(N번째 출처)의 문서 게시 정보로 참고한 문서를 만든다.
 * 거절 문장만 있는 답에는 정해 둔 안내를 붙이고 참고한 문서를 보이지 않는다. 확인 줄로 시작하고 결론 줄이 있는 답은
 * 결론 줄머리 뒤의 글만 보인다({@link WorkingLines}). 답이 쓴 근거가 표 블록(표 번호가 있는 블록)이면 그 표를 보여 줄 표로 고른다.
 * 답 글에 표 안내 문장이 있는지는 보지 않는다(표 블록을 인용하고 값을 글로 답해도 화면에 원본 표가 나와야 한다). 다만 표 안내 문장이 있는데
 * 보여 줄 표가 하나도 없으면 거절 문장만 있는 답으로 바꾼다(#391). 출처 번호는 확인 줄까지 포함한 원문 전체에서 모은다. 같은 원문과
 * 출처 목록이면 결과가 같아서, 대화 기록을 다시 열 때도 저장한 원문으로 다시 만든다.</p>
 */
@Component
public class ScreenAnswerMaker {

    // 출처 번호 목록('출처 1', 묶어 쓴 '출처 1, 3', '출처 1, 출처 3')
    private static final String CITATION_NUMBERS = "출처\\s*\\d+(?:\\s*[,·]\\s*(?:출처\\s*)?\\d+)*";
    // 출처 번호 하나. 모델이 대괄호 대신 둥근 괄호로 쓰기도 한다. 흐르는 답을 거르는 CitationStreamFilter와 함께 쓴다
    static final String CITATION_TEXT = "(?:\\[" + CITATION_NUMBERS + "\\]|\\(" + CITATION_NUMBERS + "\\))";
    // 출처 번호와 그 앞의 공백·줄바꿈. 답 끝의 '\n\n[출처 1]'과 문장 안의 ' [출처 2]'를 함께 지운다
    private static final Pattern CITATION = Pattern.compile("\\s*" + CITATION_TEXT);
    // 문장 맨 앞 출처 번호에 공백 없이 붙은 '에 따르면', '에 의하면'. 번호만 지우면 이 말이 앞 문장에 붙어 남는다.
    // 앞에 낱말이 있으면('학칙 [출처 1]에 따르면') 그 낱말에 걸리는 말이라 지우지 않는다
    private static final Pattern LEADING_CITATION_PHRASE = Pattern.compile(
            "((?m:^)[\\s*•-]*|[.!?,:]\\s*)" + CITATION_TEXT + "에\\s+(?:따르|의하)면,?[ \\t]*");
    private static final Pattern NUMBER = Pattern.compile("\\d+");
    private static final Pattern ANGLE_LINK = Pattern.compile("<(https?://[^\\s<>]+)>");
    // 답 속 링크. 끝은 공백·꺾쇠·따옴표·괄호·한글 앞에서 끊는다(모델이 '…/form이며'처럼 링크 바로 뒤에 조사를 붙여 쓴다)
    private static final Pattern LINK = Pattern.compile("https?://[^\\s<>\"'()\\[\\]{}\\u3131-\\u318E\\uAC00-\\uD7A3]+");
    // 링크 끝에 붙은 문장부호는 링크가 아니라 문장의 것이다(문장 끝 마침표, 쉼표 등)
    private static final String TRAILING_PUNCTUATION = ".,;:!?";
    private static final Pattern BOARD_NUMBER = Pattern.compile("\\(\\d+\\)$");
    // 대장의 게시판 이름은 '게시판(번호)' 또는 분류가 붙은 '게시판(번호)·분류'(예: 정보목록(32)·학사규정) 꼴이다
    private static final String BOARD_CATEGORY_SEPARATOR = "·";
    private static final String NOTICE = "공지";
    private static final String HOMEPAGE = " 홈페이지";
    // AI 서버 출처 항목의 표 번호 칸
    private static final String TABLE_NUMBERS = "table_numbers";

    private final DocumentRepository documentRepository;
    private final String refusalSentence;
    private final RefusalGuidance refusalGuidance;
    private final String tablePointerSentence;

    /**
     * @param documentRepository 참고한 문서의 게시 정보를 읽는다
     * @param refusalSentence    모델이 학습으로 쓰는 거절 문장(AI 서버 운영 규칙 9·11과 같아야 한다)
     * @param retryHint          정해 둔 안내: 다시 묻는 방법
     * @param contactLabel       정해 둔 안내: 문의처 안내 이름
     * @param contactUrl         정해 둔 안내: 문의처 안내 주소
     * @param tablePointerSentence 모델이 학습으로 쓰는 표 안내 문장. 이 문장이 있는데 보여 줄 표가 없는 답은 거절 문장으로 바꾼다. 비어 있으면 바꾸지 않는다
     */
    public ScreenAnswerMaker(DocumentRepository documentRepository,
                             @Value("${chat.answer.refusal-sentence}") String refusalSentence,
                             @Value("${chat.answer.retry-hint}") String retryHint,
                             @Value("${chat.answer.contact-label}") String contactLabel,
                             @Value("${chat.answer.contact-url}") String contactUrl,
                             @Value("${chat.answer.table-pointer-sentence}") String tablePointerSentence) {
        this.documentRepository = documentRepository;
        this.refusalSentence = refusalSentence.strip();
        this.refusalGuidance = new RefusalGuidance(retryHint, contactLabel, contactUrl);
        this.tablePointerSentence = comparable(tablePointerSentence);
    }

    /**
     * 모델 원문 답과 출처 목록(근거 블록 순서)으로 화면용 답을 만든다.
     *
     * @param rawAnswer 모델 원문 답. null이면 빈 답
     * @param sources   AI 서버가 돌려준 출처 목록. N번째가 근거 블록 [출처 N]이다
     * @return 화면용 답
     */
    public ScreenAnswer make(String rawAnswer, List<Map<String, Object>> sources) {
        String raw = rawAnswer == null ? "" : rawAnswer;
        List<Integer> cited = new ArrayList<>();
        Matcher matcher = CITATION.matcher(raw);
        while (matcher.find()) {
            Matcher numbers = NUMBER.matcher(matcher.group());
            while (numbers.find()) {
                int number = Integer.parseInt(numbers.group());
                if (!cited.contains(number)) {
                    cited.add(number);
                }
            }
        }
        // 확인 줄을 떼는 일은 거절 비교보다 먼저 한다. 결론이 거절 문장뿐인 답에도 정해 둔 안내가 붙게 하기 위해서다
        Optional<String> conclusion = WorkingLines.conclusionOf(raw).map(ScreenAnswerMaker::screenText)
                .filter(text -> !text.isEmpty());
        // 확인 줄로 시작했는데 결론이 없거나 비었으면 원문을 그대로 보인다(빈 답이 화면에 나가지 않게)
        String text = conclusion.orElseGet(() -> screenText(raw));
        boolean workingLinesRemoved = conclusion.isPresent();
        if (text.equals(refusalSentence)) {
            return refusal(cited, workingLinesRemoved, false);
        }
        List<Map<String, Object>> citedSources = citedSources(cited, sources);
        Map<Long, Document> documents = activeDocuments(
                citedSources.stream().flatMap(source -> documentId(source).stream()).distinct().toList());
        List<TableRef> tableRefs = tableRefs(citedSources, documents);
        // 표 안내 문장만 나가고 표가 붙지 않는 답을 막는다. 거절 답과 같은 모양이라 못 답한 질문에도 모인다
        if (tableRefs.isEmpty() && pointsToTable(text)) {
            return refusal(cited, workingLinesRemoved, true);
        }
        return new ScreenAnswer(text, references(documents), null, List.copyOf(cited), findLinks(text),
                workingLinesRemoved, tableRefs, List.copyOf(documents.keySet()), false);
    }

    // 거절 문장만 있는 답. 정해 둔 안내를 붙이고 참고한 문서와 표는 붙이지 않는다
    private ScreenAnswer refusal(List<Integer> cited, boolean workingLinesRemoved, boolean pointerWithoutTable) {
        return new ScreenAnswer(refusalSentence, List.of(), refusalGuidance, List.copyOf(cited),
                findLinks(refusalSentence), workingLinesRemoved, List.of(), List.of(), pointerWithoutTable);
    }

    // 표 안내 문장이 있는 답인지
    private boolean pointsToTable(String text) {
        return !tablePointerSentence.isEmpty() && comparable(text).contains(tablePointerSentence);
    }

    // 공백과 마침표를 지운 글. 모델이 띄어쓰기나 끝 마침표를 달리 써도 같은 문장으로 본다
    private static String comparable(String text) {
        return text.replaceAll("[\\s.]", "");
    }

    // 출처 번호(문장 맨 앞이면 붙은 '에 따르면'까지)를 지우고 꺾쇠 친 링크를 푼 화면 글
    private static String screenText(String answer) {
        String withoutPhrases = LEADING_CITATION_PHRASE.matcher(answer).replaceAll("$1");
        String withoutCitations = CITATION.matcher(withoutPhrases).replaceAll("");
        return tidy(ANGLE_LINK.matcher(withoutCitations).replaceAll("$1"));
    }

    /**
     * 답 글 속 링크를 찾는다. 끝은 공백·꺾쇠·따옴표·괄호·한글 앞에서 끊고, 끝에 붙은 문장부호는 뺀다.
     *
     * @param text 화면용 답 글
     * @return 나온 순서대로의 링크와 그 자리
     */
    static List<AnswerLink> findLinks(String text) {
        List<AnswerLink> links = new ArrayList<>();
        Matcher matcher = LINK.matcher(text);
        while (matcher.find()) {
            int end = matcher.end();
            while (end > matcher.start() && TRAILING_PUNCTUATION.indexOf(text.charAt(end - 1)) >= 0) {
                end--;
            }
            // 'https://' 뒤에 주소가 없으면 링크가 아니다
            if (end > text.indexOf("://", matcher.start()) + 3) {
                links.add(new AnswerLink(matcher.start(), end, text.substring(matcher.start(), end)));
            }
        }
        return List.copyOf(links);
    }

    // 답이 쓴 근거(나온 순서). 범위 밖 번호는 뺀다
    private static List<Map<String, Object>> citedSources(List<Integer> cited, List<Map<String, Object>> sources) {
        if (sources == null) {
            return List.of();
        }
        return cited.stream()
                .filter(number -> number >= 1 && number <= sources.size())
                .map(number -> sources.get(number - 1))
                .toList();
    }

    /**
     * 인용한 해와 다른 해의 판을 보였으면 참고한 문서도 보인 판의 문서로 바꾼다(표와 출처의 해가 어긋나지 않게, #299).
     *
     * @param screenAnswer 화면용 답
     * @param tables       답에 붙인 표
     * @return 참고한 문서
     */
    public List<ReferenceDocument> references(ScreenAnswer screenAnswer, AnswerTables tables) {
        Map<Long, Long> shown = tables.shownDocuments();
        if (shown.isEmpty()) {
            return screenAnswer.references();
        }
        List<Long> tableDocuments = tables.tables().stream().map(AnswerTable::documentId).toList();
        // 인용한 문서의 다른 표를 그대로 보였으면 그 문서도 남긴다
        return references(activeDocuments(screenAnswer.citedDocumentIds().stream()
                .flatMap(id -> !shown.containsKey(id) ? Stream.of(id)
                        : tableDocuments.contains(id) ? Stream.of(shown.get(id), id) : Stream.of(shown.get(id)))
                .distinct().toList()));
    }

    // 답이 쓴 근거의 문서(나온 순서). 지운 문서는 뺀다
    private Map<Long, Document> activeDocuments(Collection<Long> documentIds) {
        if (documentIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Document> found = documentRepository.findAllById(documentIds).stream()
                .filter(document -> Boolean.TRUE.equals(document.getIsActive()))
                .collect(Collectors.toMap(Document::getId, document -> document));
        Map<Long, Document> documents = new LinkedHashMap<>();
        documentIds.stream().filter(found::containsKey).forEach(id -> documents.put(id, found.get(id)));
        return documents;
    }

    private static List<ReferenceDocument> references(Map<Long, Document> documents) {
        // 같은 게시글로 연결되는 문서(같은 글의 첨부 여럿)는 한 번만 보이고 첨부 파일 이름을 합친다
        Map<String, ReferenceDocument> byLink = new LinkedHashMap<>();
        for (Document document : documents.values()) {
            ReferenceDocument reference = toReference(document);
            byLink.merge(reference.title() + "\n" + reference.url(), reference, ReferenceDocument::withAttachmentsOf);
        }
        return List.copyOf(byLink.values());
    }

    // 보여 줄 표: 답이 쓴 근거 가운데 표 블록의 표(나온 순서, 같은 표는 한 번). 글 블록은 표 번호가 없어 고르지 않는다. 지운 문서의 표는 참고한 문서에 없으므로 뺀다
    private List<TableRef> tableRefs(List<Map<String, Object>> citedSources, Map<Long, Document> documents) {
        return citedSources.stream()
                .flatMap(source -> documentId(source).map(documents::get).stream()
                        .flatMap(document -> tableNumbers(source).stream()
                                .map(number -> new TableRef(document.getId(), number))))
                .distinct()
                .toList();
    }

    // 출처 항목의 표 번호 목록. 이 칸이 생기기 전 기록에는 없고, 저장한 JSON에서 읽은 값이라 숫자가 아닌 것은 버린다
    private static List<Integer> tableNumbers(Map<String, Object> source) {
        if (!(source.get(TABLE_NUMBERS) instanceof List<?> numbers)) {
            return List.of();
        }
        return numbers.stream().filter(Number.class::isInstance).map(number -> ((Number) number).intValue()).toList();
    }

    // 문서 하나의 참고한 문서. 표가 든 문서의 제목과 원문 보기에도 쓴다
    static ReferenceDocument toReference(Document document) {
        DocumentOrigin origin = document.getOrigin();
        boolean underPost = origin.parentTitle() != null;
        String title = underPost ? origin.parentTitle()
                : origin.title() != null ? origin.title() : document.getOriginalName();
        String url = underPost ? origin.parentUrl() : document.getSourceUrl();
        List<String> attachments = underPost && origin.title() != null ? List.of(origin.title()) : List.of();
        String postedAt = document.getSourcePostedAt() == null ? null : document.getSourcePostedAt().toString();
        return new ReferenceDocument(siteLabel(origin.siteName()), boardLabel(origin.board()), title, url, attachments,
                postedAt);
    }

    static String siteLabel(String siteName) {
        return siteName == null ? null : siteName + HOMEPAGE;
    }

    /**
     * 대장의 게시판 이름을 화면 문구로 바꾼다: '학사(11)' → '학사 공지', '입학 공지(9)' → '입학 공지',
     * 분류가 붙은 '정보목록(32)·학사규정' → '학사규정'.
     */
    static String boardLabel(String board) {
        if (board == null) {
            return null;
        }
        int separator = board.lastIndexOf(BOARD_CATEGORY_SEPARATOR);
        if (separator >= 0) {
            return board.substring(separator + 1).strip();
        }
        String name = BOARD_NUMBER.matcher(board.strip()).replaceAll("").strip();
        return name.endsWith(NOTICE) ? name : name + " " + NOTICE;
    }

    private static Optional<Long> documentId(Map<String, Object> source) {
        Object value = source == null ? null : source.get("document_id");
        if (value == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(Long.parseLong(String.valueOf(value)));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    // 지운 출처 번호가 남긴 빈칸과 빈 줄을 정리한다
    private static String tidy(String text) {
        return text.replaceAll("[ \\t]+\\n", "\n").replaceAll("\\n{3,}", "\n\n").strip();
    }
}

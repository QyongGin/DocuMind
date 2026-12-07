package com.documind.documind.domain.chat;

import com.documind.documind.domain.admin.PromptConfigResponse;
import com.documind.documind.domain.admin.PromptConfigService;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentEdition;
import com.documind.documind.domain.document.DocumentOrigin;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentSource;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTableResponse;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse;
import com.documind.documind.global.infra.fastapi.FastApiQueryResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 답에 붙는 표: 바로 받는 답, 다시 연 대화 기록, 개발자 정보. 데이터는 지어낸 학교(가나대학)다.
 *
 * <p>H2는 source_docs(JSON 칸)를 문자열로 저장해 출처 목록을 다시 읽지 못하므로 저장소를 대신해 서비스만 본다.</p>
 */
class ChatAnswerTableTest {

    private static final String SESSION_KEY = "table-session-key";
    private static final String RAW = "아래 표에서 확인하세요.\n\n[출처 1]";
    private static final String SOURCES = "[{\"document_id\":\"51\",\"table_numbers\":[1]}]";
    // 표 번호가 없는 글 블록
    private static final String TEXT_SOURCES = "[{\"document_id\":\"51\",\"table_numbers\":[]}]";

    private final ChatSessionRepository chatSessionRepository = mock(ChatSessionRepository.class);
    private final ChatMessageRepository chatMessageRepository = mock(ChatMessageRepository.class);
    private final ChatMessageTraceRepository chatMessageTraceRepository = mock(ChatMessageTraceRepository.class);
    private final DocumentRepository documentRepository = mock(DocumentRepository.class);
    private final SourceDocumentMetadataEnricher enricher = mock(SourceDocumentMetadataEnricher.class);
    private final PromptConfigService promptConfigService = mock(PromptConfigService.class);
    private final FastApiClient fastApiClient = mock(FastApiClient.class);
    private final ChatSession session = ChatSession.create(null, SESSION_KEY, "가나대학 등록금");

    private final ChatService chatService = new ChatService(
            chatSessionRepository,
            chatMessageRepository,
            mock(ChatFeedbackRepository.class),
            chatMessageTraceRepository,
            mock(ChatStreamPersistenceService.class),
            enricher,
            new ScreenAnswerMaker(documentRepository, "학교 홈페이지 안내에서 찾지 못했습니다.", "다시 질문하기", "전화번호 안내",
                    "https://www.ganada.ac.kr/phone", "아래 표에서 확인하세요."),
            new AnswerTableLoader(fastApiClient, documentRepository, 2),
            promptConfigService,
            fastApiClient,
            mock(EntityManager.class),
            new ObjectMapper()
    );

    @BeforeEach
    void setUp() {
        Document document = Document.create(null, null, "f-51", "등록금.pdf", 10L, "application/pdf",
                DocumentSource.EMPTY, null);
        ReflectionTestUtils.setField(document, "id", 51L);
        document.applyOrigin(new DocumentOrigin("www", "학교", "등록(13)", "가나대학 등록금 안내", null, null));
        when(enricher.enrich(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(documentRepository.findAllById(any())).thenReturn(List.of(document));
        when(documentRepository.findByIdAndIsActiveTrue(any())).thenReturn(Optional.empty());
        when(documentRepository.findByIdAndIsActiveTrue(51L)).thenReturn(Optional.of(document));
        when(fastApiClient.getDocumentTable(51L, 1)).thenReturn(new FastApiDocumentTableResponse(51L, 1,
                new FastApiDocumentTableResponse.Table("1. 계열별 등록금", 2027, "odl", List.of("계열 | 등록금"),
                        List.of("계열 | 등록금", "공학 | 380만원"), List.of()), null));
        when(chatSessionRepository.findBySessionKey(SESSION_KEY)).thenReturn(Optional.of(session));
        when(chatSessionRepository.findByIdAndSessionKey(1L, SESSION_KEY)).thenReturn(Optional.of(session));
    }

    @Test
    @DisplayName("바로 받는 답에 인용한 출처의 표가 붙고, 저장하는 출처에 표 번호가 남는다")
    void chat_attachesTable() throws Exception {
        FastApiQueryResponse aiResponse = new FastApiQueryResponse();
        ReflectionTestUtils.setField(aiResponse, "answer", RAW);
        ReflectionTestUtils.setField(aiResponse, "sources",
                List.of(Map.of("document_id", "51", "table_numbers", List.of(1))));
        PromptConfigResponse prompt = mock(PromptConfigResponse.class);
        when(promptConfigService.getCurrent()).thenReturn(prompt);
        when(fastApiClient.query(any(), anyInt(), any())).thenReturn(aiResponse);
        ChatRequest request = new ChatRequest();
        ReflectionTestUtils.setField(request, "question", "가나대학 등록금 얼마예요?");
        ReflectionTestUtils.setField(request, "sessionKey", SESSION_KEY);
        ReflectionTestUtils.setField(request, "topK", 8);

        ChatResponse response = chatService.chat(request, null);

        assertEquals("아래 표에서 확인하세요.", response.getAnswer());
        assertEquals(List.of("2027학년도 계열별 등록금"), response.getTables().stream().map(AnswerTable::title).toList());
        ArgumentCaptor<ChatMessage> saved = ArgumentCaptor.forClass(ChatMessage.class);
        verify(chatMessageRepository).save(saved.capture());
        ObjectMapper mapper = new ObjectMapper();
        assertEquals(mapper.readTree(SOURCES), mapper.readTree(saved.getValue().getSourceDocs()));
    }

    @Test
    @DisplayName("표 안내 문장 없이 표 블록을 최대 개수보다 많이 인용하면 인용한 순서대로 최대 개수까지만 붙인다")
    void chat_attachesTablesUpToMaxWithoutPointer() {
        for (int number : new int[]{2, 3}) {
            when(fastApiClient.getDocumentTable(51L, number)).thenReturn(new FastApiDocumentTableResponse(51L, number,
                    new FastApiDocumentTableResponse.Table(number + ". 학과별 정원", 2027, "odl", List.of("학과 | 정원"),
                            List.of("학과 | 정원", "가나학과 | 40"), List.of()), null));
        }
        FastApiQueryResponse aiResponse = new FastApiQueryResponse();
        ReflectionTestUtils.setField(aiResponse, "answer", "공학 계열 등록금은 380만원이고 가나학과 정원은 40명입니다.\n\n[출처 3, 1, 2]");
        ReflectionTestUtils.setField(aiResponse, "sources", List.of(
                Map.of("document_id", "51", "table_numbers", List.of(1)),
                Map.of("document_id", "51", "table_numbers", List.of(2)),
                Map.of("document_id", "51", "table_numbers", List.of(3))));
        PromptConfigResponse prompt = mock(PromptConfigResponse.class);
        when(promptConfigService.getCurrent()).thenReturn(prompt);
        when(fastApiClient.query(any(), anyInt(), any())).thenReturn(aiResponse);
        ChatRequest request = new ChatRequest();
        ReflectionTestUtils.setField(request, "question", "가나대학 등록금과 정원 알려 주세요");
        ReflectionTestUtils.setField(request, "sessionKey", SESSION_KEY);
        ReflectionTestUtils.setField(request, "topK", 8);

        ChatResponse response = chatService.chat(request, null);

        assertEquals("공학 계열 등록금은 380만원이고 가나학과 정원은 40명입니다.", response.getAnswer());
        assertEquals(List.of("2027학년도 학과별 정원", "2027학년도 계열별 등록금"),
                response.getTables().stream().map(AnswerTable::title).toList());
    }

    @Test
    @DisplayName("대화 기록을 다시 열면 저장한 원문과 출처 목록으로 같은 표가 보이고(표 안내 문장이 없어도 표 블록을 인용했으면), 같은 표는 한 번만 조회한다")
    void history_showsSameTable() {
        ChatMessage plain = message("휴학은 8월 29일까지입니다.\n\n[출처 1]", TEXT_SOURCES);
        ChatMessage valueAnswer = message("공학 계열 등록금은 380만원입니다.\n\n[출처 1]", SOURCES);
        when(chatMessageRepository.findByChatSessionIdOrderByCreatedAtAsc(1L))
                .thenReturn(List.of(message(RAW, SOURCES), plain, message(RAW, SOURCES), valueAnswer));

        List<ChatMessageResponse> messages = chatService.getSessionDetail(1L, null, SESSION_KEY).getMessages();

        assertEquals(List.of("계열 | 등록금", "공학 | 380만원"), messages.get(0).getTables().get(0).lines());
        assertEquals(List.of(), messages.get(1).getTables());
        assertEquals(1, messages.get(2).getTables().size());
        assertEquals("공학 계열 등록금은 380만원입니다.", messages.get(3).getAnswer());
        assertEquals(List.of("2027학년도 계열별 등록금"), messages.get(3).getTables().stream().map(AnswerTable::title).toList());
        verify(fastApiClient, times(1)).getDocumentTable(51L, 1);
    }

    @Test
    @DisplayName("AI 서버가 꺼져 있어도 대화 기록은 표 없이 열린다")
    void history_opensWithoutTablesWhenAiServerIsDown() {
        when(fastApiClient.getDocumentTable(51L, 1)).thenThrow(new CustomException(ErrorCode.FASTAPI_CONNECTION_FAILED));
        when(chatMessageRepository.findByChatSessionIdOrderByCreatedAtAsc(1L)).thenReturn(List.of(message(RAW, SOURCES)));

        ChatMessageResponse response = chatService.getSessionDetail(1L, null, SESSION_KEY).getMessages().get(0);

        assertEquals("아래 표에서 확인하세요.", response.getAnswer());
        assertEquals(List.of(), response.getTables());
        assertEquals("가나대학 등록금 안내", response.getReferences().get(0).title());
    }

    @Test
    @DisplayName("개발자 정보에 붙인 표의 문서 번호와 표 번호, 못 붙인 이유가 있다")
    void devInfo_showsLookups() {
        when(chatMessageRepository.findById(9L)).thenReturn(Optional.of(
                message(RAW, "[{\"document_id\":\"51\",\"table_numbers\":[1,2]}]")));
        when(fastApiClient.getDocumentTable(51L, 2))
                .thenReturn(new FastApiDocumentTableResponse(51L, 2, null, "table_not_found"));

        assertEquals(List.of(new AnswerTables.Lookup(51L, 1, "2027학년도 계열별 등록금", null),
                new AnswerTables.Lookup(51L, 2, null, "table_not_found")), chatService.getDevInfo(9L).tables());
    }

    @Test
    @DisplayName("다른 해 판: 바로 받는 답과 다시 연 기록 모두 질문의 해의 표를 보이고 참고한 문서를 그 판의 문서로 맞춘다")
    void editions_inChatAndHistory() {
        givenEditions();
        FastApiQueryResponse aiResponse = new FastApiQueryResponse();
        ReflectionTestUtils.setField(aiResponse, "answer", RAW);
        ReflectionTestUtils.setField(aiResponse, "sources", List.of(Map.of("document_id", "51", "table_numbers", List.of(1))));
        when(promptConfigService.getCurrent()).thenReturn(mock(PromptConfigResponse.class));
        when(fastApiClient.query(any(), anyInt(), any())).thenReturn(aiResponse);
        ChatRequest request = new ChatRequest();
        ReflectionTestUtils.setField(request, "question", "2026학년도 등록금 얼마예요?");
        ReflectionTestUtils.setField(request, "sessionKey", SESSION_KEY);
        ChatMessage asked2026 = ChatMessage.create(session, "2026학년도 등록금 얼마예요?");
        asked2026.complete("화면용 답", RAW, SOURCES);
        when(chatMessageRepository.findByChatSessionIdOrderByCreatedAtAsc(1L)).thenReturn(List.of(asked2026, message(RAW, SOURCES)));

        ChatResponse response = chatService.chat(request, null);
        List<ChatMessageResponse> history = chatService.getSessionDetail(1L, null, SESSION_KEY).getMessages();

        assertEquals("2026학년도 계열별 등록금", response.getTables().get(0).title());
        assertEquals("가나대학 2026 등록금 안내", response.getReferences().get(0).title());
        assertEquals("2026학년도 계열별 등록금", history.get(0).getTables().get(0).title());
        assertEquals("가나대학 2026 등록금 안내", history.get(0).getReferences().get(0).title());
        // 질문에 해가 없으면 최근 판(인용한 문서)
        assertEquals("2027학년도 계열별 등록금", history.get(1).getTables().get(0).title());
        assertEquals("가나대학 등록금 안내", history.get(1).getReferences().get(0).title());
    }

    @Test
    @DisplayName("다른 해 판 조회: 내 답에서 고를 수 있는 표만 주고, 남의 답과 그 답에 없는 표는 404다")
    void answerTable_onlySelectableTablesOfMyAnswer() {
        when(chatMessageRepository.findByIdAndSessionKey(9L, SESSION_KEY)).thenReturn(Optional.of(message(RAW, SOURCES)));

        assertEquals("2027학년도 계열별 등록금",
                chatService.getAnswerTable(9L, null, SESSION_KEY, new TableRef(51L, 1)).title());
        assertError(ErrorCode.ANSWER_TABLE_NOT_FOUND, () -> chatService.getAnswerTable(9L, null, SESSION_KEY, new TableRef(51L, 2)));
        assertError(ErrorCode.ANSWER_TABLE_NOT_FOUND, () -> chatService.getAnswerTable(9L, null, SESSION_KEY, new TableRef(52L, 1)));
        assertError(ErrorCode.CHAT_MESSAGE_NOT_FOUND, () -> chatService.getAnswerTable(9L, null, "other", new TableRef(51L, 1)));
        assertError(ErrorCode.CHAT_MESSAGE_NOT_FOUND, () -> chatService.getAnswerTable(9L, null, null, new TableRef(51L, 1)));
    }

    @Test
    @DisplayName("다른 해 판 조회: 글 블록만 인용한 답에서는 표를 주지 않고, 지금 줄 수 없으면 조회 실패를 알린다")
    void answerTable_withoutTableBlockOrTable() {
        when(chatMessageRepository.findByIdAndUserId(9L, 3L))
                .thenReturn(Optional.of(message("휴학은 8월까지입니다.\n\n[출처 1]", TEXT_SOURCES)), Optional.of(message(RAW, SOURCES)));
        when(fastApiClient.getDocumentTable(51L, 1)).thenReturn(new FastApiDocumentTableResponse(51L, 1, null, "load_failed"));

        assertError(ErrorCode.ANSWER_TABLE_NOT_FOUND, () -> chatService.getAnswerTable(9L, 3L, null, new TableRef(51L, 1)));
        assertError(ErrorCode.FASTAPI_QUERY_FAILED, () -> chatService.getAnswerTable(9L, 3L, null, new TableRef(51L, 1)));
    }

    // 인용한 2027년 문서(51)와 같은 묶음의 2026년 문서(50)
    private void givenEditions() {
        Document current = documentRepository.findByIdAndIsActiveTrue(51L).orElseThrow();
        ReflectionTestUtils.setField(current, "academicYear", 2027);
        current.applyEdition(new DocumentEdition("등록금", false));
        Document past = Document.create(null, null, "f-50", "옛 등록금.pdf", 10L, "application/pdf",
                new DocumentSource(null, null, null, 2026), null);
        ReflectionTestUtils.setField(past, "id", 50L);
        past.applyOrigin(new DocumentOrigin("www", "학교", "등록(13)", "가나대학 2026 등록금 안내", null, null));
        past.applyEdition(new DocumentEdition("등록금", true));
        when(documentRepository.findAllByGroupKeyAndIsActiveTrueAndAcademicYearNotNullOrderByAcademicYearDescIdAsc("등록금"))
                .thenReturn(List.of(current, past));
        when(documentRepository.findAllById(any())).thenAnswer(invocation -> {
            Collection<?> ids = invocation.getArgument(0);
            return Stream.of(current, past).filter(document -> ids.contains(document.getId())).toList();
        });
        for (long id : new long[]{50L, 51L}) {
            when(fastApiClient.getDocumentTables(id)).thenReturn(new FastApiDocumentTablesResponse(id,
                    List.of(new FastApiDocumentTablesResponse.Summary(1, "", List.of("계열 | 등록금"))), null));
        }
        when(fastApiClient.getDocumentTable(50L, 1)).thenReturn(new FastApiDocumentTableResponse(50L, 1,
                new FastApiDocumentTableResponse.Table("1. 계열별 등록금", 2026, "odl", List.of("계열 | 등록금"),
                        List.of("계열 | 등록금", "공학 | 370만원"), List.of()), null));
    }

    private static void assertError(ErrorCode expected, Executable action) {
        assertEquals(expected, assertThrows(CustomException.class, action).getErrorCode());
    }

    private ChatMessage message(String rawAnswer, String sourceDocs) {
        ChatMessage message = ChatMessage.create(session, "가나대학 등록금 얼마예요?");
        message.complete("저장할 때의 화면용 답", rawAnswer, sourceDocs);
        return message;
    }
}

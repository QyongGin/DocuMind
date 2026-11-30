package com.documind.documind.domain.chat;

import com.documind.documind.domain.admin.PromptConfigResponse;
import com.documind.documind.domain.admin.PromptConfigService;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentOrigin;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentSource;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTableResponse;
import com.documind.documind.global.infra.fastapi.FastApiQueryResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    private final ChatSessionRepository chatSessionRepository = mock(ChatSessionRepository.class);
    private final ChatMessageRepository chatMessageRepository = mock(ChatMessageRepository.class);
    private final ChatMessageTraceRepository chatMessageTraceRepository = mock(ChatMessageTraceRepository.class);
    private final DocumentRepository documentRepository = mock(DocumentRepository.class);
    private final PromptConfigService promptConfigService = mock(PromptConfigService.class);
    private final FastApiClient fastApiClient = mock(FastApiClient.class);
    private final ChatSession session = ChatSession.create(null, SESSION_KEY, "가나대학 등록금");

    private final ChatService chatService = new ChatService(
            chatSessionRepository,
            chatMessageRepository,
            mock(ChatFeedbackRepository.class),
            chatMessageTraceRepository,
            mock(ChatStreamPersistenceService.class),
            new SourceDocumentMetadataEnricher(documentRepository),
            new ScreenAnswerMaker(documentRepository, "학교 홈페이지 안내에서 찾지 못했습니다.", "다시 질문하기", "전화번호 안내",
                    "https://www.ganada.ac.kr/phone", "아래 표에서 확인하세요.", 2),
            new AnswerTableLoader(fastApiClient),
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
        when(documentRepository.findAllById(any())).thenReturn(List.of(document));
        when(documentRepository.findByIdAndIsActiveTrue(any())).thenReturn(Optional.empty());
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
    @DisplayName("대화 기록을 다시 열면 저장한 원문과 출처 목록으로 같은 표가 보이고, 같은 표는 한 번만 조회한다")
    void history_showsSameTable() {
        ChatMessage plain = message("휴학은 8월 29일까지입니다.\n\n[출처 1]", SOURCES);
        when(chatMessageRepository.findByChatSessionIdOrderByCreatedAtAsc(1L))
                .thenReturn(List.of(message(RAW, SOURCES), plain, message(RAW, SOURCES)));

        List<ChatMessageResponse> messages = chatService.getSessionDetail(1L, null, SESSION_KEY).getMessages();

        assertEquals(List.of("계열 | 등록금", "공학 | 380만원"), messages.get(0).getTables().get(0).lines());
        assertEquals(List.of(), messages.get(1).getTables());
        assertEquals(1, messages.get(2).getTables().size());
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

    private ChatMessage message(String rawAnswer, String sourceDocs) {
        ChatMessage message = ChatMessage.create(session, "가나대학 등록금 얼마예요?");
        message.complete("저장할 때의 화면용 답", rawAnswer, sourceDocs);
        return message;
    }
}

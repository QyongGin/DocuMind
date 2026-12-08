package com.documind.documind.domain.chat;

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
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * SSE 스트림 상태 객체의 완료·중단 저장 흐름을 검증하는 단위 테스트.
 */
class SseStreamingContextTest {

    private static final Long MESSAGE_ID = 1L;
    private static final Long SESSION_ID = 10L;
    private static final String DONE_WITH_TABLE = """
            {"done":true,"answer":"아래 표에서 확인하세요.\\n\\n[출처 1]","sources":[{"document_id":"5","table_numbers":[7]}]}""";

    private final SseEmitter emitter = mock(SseEmitter.class);
    private final ChatStreamPersistenceService persistenceService = mock(ChatStreamPersistenceService.class);
    private final SourceDocumentMetadataEnricher sourceDocumentMetadataEnricher = mock(SourceDocumentMetadataEnricher.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final DocumentRepository documentRepository = mock(DocumentRepository.class);
    private final FastApiClient fastApiClient = mock(FastApiClient.class);
    // 표 조회는 test가 정한 때에 돈다. 조회가 스트림 스레드를 막지 않는지 보기 위해서다
    private final List<Runnable> tableTasks = new ArrayList<>();
    private final AnswerTableLoader answerTableLoader = new AnswerTableLoader(fastApiClient, documentRepository, 2, tableTasks::add);

    @Test
    @DisplayName("done 이벤트 수신 시 완성 답변을 저장하고 이후 연결 종료에서는 부분 답변을 저장하지 않음")
    void onToken_withDoneEvent_savesFinalAnswerOnly() {
        SseStreamingContext context = createContext();

        context.onToken("{\"token\":\"안녕\"}");
        context.onToken("{\"token\":\"하세요\"}");
        context.onToken("{\"done\":true,\"sources\":[{\"source\":\"guide.pdf\"}]}");
        context.onClientDisconnect();

        verify(persistenceService).completeMessage(
                eq(MESSAGE_ID),
                eq(SESSION_ID),
                eq("안녕하세요"),
                eq("안녕하세요"),
                eq("[{\"source\":\"guide.pdf\"}]"),
                eq(false)
        );
        verify(persistenceService, never()).savePartialAnswer(any(), any());
    }

    @Test
    @DisplayName("클라이언트 연결 종료 시 FastAPI 구독을 취소하고 누적된 부분 답변을 저장함")
    void onClientDisconnect_savesPartialAnswerAndDisposesSubscription() {
        Disposable subscription = mock(Disposable.class);
        SseStreamingContext context = createContext();
        context.attachSubscription(subscription);

        context.onToken("{\"token\":\"부분\"}");
        context.onToken("{\"token\":\"답변\"}");
        context.onClientDisconnect();

        verify(subscription).dispose();
        verify(persistenceService).savePartialAnswer(MESSAGE_ID, "부분답변");
        verify(persistenceService, never()).completeMessage(any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    @DisplayName("토큰 전송 실패 시 안전 오류 답변 대신 누적된 부분 답변을 저장함")
    void onToken_withSendFailure_savesPartialAnswer() throws Exception {
        Disposable subscription = mock(Disposable.class);
        SseStreamingContext context = createContext();
        context.attachSubscription(subscription);
        doThrow(new IOException("broken pipe"))
                .when(emitter)
                .send(any(SseEmitter.SseEventBuilder.class));

        context.onToken("{\"token\":\"부분\"}");

        verify(subscription).dispose();
        verify(persistenceService).savePartialAnswer(MESSAGE_ID, "부분");
        verify(persistenceService, never()).completeMessage(any(), any(), any(), any(), any(), anyBoolean());
        verify(emitter).complete();
    }

    @Test
    @DisplayName("done 이벤트에 answer가 포함되면 누적 버퍼보다 answer 값을 우선 저장함")
    void onToken_withDoneAnswer_usesAnswerField() {
        SseStreamingContext context = createContext();

        context.onToken("{\"token\":\"검색\"}");
        context.onToken("{\"done\":true,\"answer\":\"검색 결과가 없습니다.\",\"sources\":[]}");

        verify(persistenceService).completeMessage(
                MESSAGE_ID,
                SESSION_ID,
                "검색 결과가 없습니다.",
                "검색 결과가 없습니다.",
                "[]",
                false
        );
    }

    @Test
    @DisplayName("done 이벤트에서 출처 번호를 지운 화면용 답을 저장·전송하고 모델 원문은 원문 칸에 저장함")
    void onToken_withCitation_savesScreenAnswerAndRawAnswer() throws Exception {
        SseStreamingContext context = createContext();

        context.onToken("{\"token\":\"휴학 신청은 8월 29일까지입니다.\"}");
        context.onToken("{\"token\":\"\\n\\n[출처 1]\"}");
        context.onToken("{\"done\":true,\"sources\":[]}");

        verify(persistenceService).completeMessage(
                MESSAGE_ID,
                SESSION_ID,
                "휴학 신청은 8월 29일까지입니다.",
                "휴학 신청은 8월 29일까지입니다.\n\n[출처 1]",
                "[]",
                false
        );
        verify(emitter, times(3)).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    @DisplayName("흐르는 토큰에서 출처 번호를 걸러 보내고(번호 중간에서 끊겨 와도), 원문은 그대로 쌓아 저장함")
    void onToken_filtersCitationsFromStreamedTokens() throws Exception {
        SseStreamingContext context = createContext();

        context.onToken("{\"token\":\"신청은 [참고] 메뉴에서 합니다.\"}");
        context.onToken("{\"token\":\" [\"}");
        context.onToken("{\"token\":\"출처\"}");
        context.onToken("{\"token\":\" 2]\"}");
        context.onToken("{\"done\":true,\"sources\":[]}");

        ArgumentCaptor<SseEmitter.SseEventBuilder> events = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter, times(3)).send(events.capture());
        String streamed = events.getAllValues().subList(0, 2).stream().map(SseStreamingContextTest::dataOf)
                .collect(java.util.stream.Collectors.joining());
        assertTrue(streamed.contains("신청은 [참고] 메뉴에서 합니다."), streamed);
        assertFalse(streamed.contains("출처"), streamed);
        verify(persistenceService).completeMessage(MESSAGE_ID, SESSION_ID, "신청은 [참고] 메뉴에서 합니다.",
                "신청은 [참고] 메뉴에서 합니다. [출처 2]", "[]", false);
    }

    @Test
    @DisplayName("확인 줄로 시작하는 답은 결론 전까지 토큰을 보내지 않고, 결론부터 흘리며, 원문 칸에는 확인 줄까지 저장함")
    void onToken_withWorkingLines_streamsConclusionOnly() throws Exception {
        SseStreamingContext context = createContext();

        context.onToken("{\"token\":\"확인\"}");
        context.onToken("{\"token\":\"한 행:\\n- 가나학과: 40명\\n- 다라학과: 35명\\n\"}");
        context.onToken("{\"token\":\"결론: 정원이 30명을 넘는 학과는\"}");
        context.onToken("{\"token\":\" 가나학과와 다라학과입니다.\\n\\n[출처 1]\"}");
        context.onToken("{\"done\":true,\"sources\":[]}");

        ArgumentCaptor<SseEmitter.SseEventBuilder> events = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter, times(3)).send(events.capture());
        String streamed = events.getAllValues().subList(0, 2).stream().map(SseStreamingContextTest::dataOf)
                .collect(java.util.stream.Collectors.joining());
        assertTrue(streamed.contains("정원이 30명을 넘는 학과는") && streamed.contains(" 가나학과와 다라학과입니다."), streamed);
        assertFalse(streamed.contains("확인") || streamed.contains("결론") || streamed.contains("출처"), streamed);
        String done = dataOf(events.getAllValues().get(2));
        assertTrue(done.contains("\"answer\":\"정원이 30명을 넘는 학과는 가나학과와 다라학과입니다.\""), done);
        verify(persistenceService).completeMessage(MESSAGE_ID, SESSION_ID,
                "정원이 30명을 넘는 학과는 가나학과와 다라학과입니다.",
                "확인한 행:\n- 가나학과: 40명\n- 다라학과: 35명\n결론: 정원이 30명을 넘는 학과는 가나학과와 다라학과입니다.\n\n[출처 1]",
                "[]", false);
    }

    @Test
    @DisplayName("확인 줄로 시작했는데 결론 없이 끝난 답은 붙잡은 원문을 done 앞에 흘리고, 화면용 답도 원문으로 보냄")
    void onToken_withWorkingLinesWithoutConclusion_sendsRawAtEnd() throws Exception {
        SseStreamingContext context = createContext();

        context.onToken("{\"token\":\"확인한 행:\\n- 가나학과: 40명\"}");
        context.onToken("{\"token\":\" [출처 1]\"}");
        context.onToken("{\"done\":true,\"sources\":[]}");

        ArgumentCaptor<SseEmitter.SseEventBuilder> events = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter, times(2)).send(events.capture());
        String flushed = dataOf(events.getAllValues().get(0));
        assertTrue(flushed.contains("확인한 행:") && !flushed.contains("출처"), flushed);
        String done = dataOf(events.getAllValues().get(1));
        assertTrue(done.contains("\"answer\":\"확인한 행:\\n- 가나학과: 40명\""), done);
    }

    @Test
    @DisplayName("확인 줄을 쓰는 도중 연결이 끊기면 그때까지의 원문을 부분 답으로 저장함")
    void onClientDisconnect_duringWorkingLines_savesRawPartialAnswer() {
        SseStreamingContext context = createContext();

        context.onToken("{\"token\":\"확인한 행:\\n- 가나학과: 40명\"}");
        context.onClientDisconnect();

        verify(persistenceService).savePartialAnswer(MESSAGE_ID, "확인한 행:\n- 가나학과: 40명");
    }

    @Test
    @DisplayName("done 이벤트의 처리 기록은 답을 저장한 뒤 따로 저장하고, 브라우저로 보내는 done 이벤트에는 넣지 않음")
    void onToken_withTrace_savesTraceAfterAnswerAndKeepsItFromBrowser() throws Exception {
        SseStreamingContext context = createContext();

        context.onToken("{\"token\":\"휴학 신청은 8월 29일까지입니다.\"}");
        context.onToken("{\"done\":true,\"sources\":[],\"trace\":{\"prompt\":\"[검색 근거] 가나대학\","
                + "\"seconds\":{\"total\":1.5}}}");

        var order = inOrder(persistenceService);
        order.verify(persistenceService).completeMessage(eq(MESSAGE_ID), eq(SESSION_ID), any(), any(), any(), anyBoolean());
        order.verify(persistenceService).saveTrace(MESSAGE_ID,
                "{\"prompt\":\"[검색 근거] 가나대학\",\"seconds\":{\"total\":1.5}}");
        ArgumentCaptor<SseEmitter.SseEventBuilder> events = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter, times(2)).send(events.capture());
        String done = dataOf(events.getAllValues().get(1));
        assertTrue(done.contains("\"answer\":\"휴학 신청은 8월 29일까지입니다.\""), done);
        assertFalse(done.contains("trace") || done.contains("검색 근거"), done);
    }

    @Test
    @DisplayName("검색 후보는 대화 기록에 저장하고, 브라우저로 보내는 done 이벤트에는 넣지 않음")
    void onToken_keepsSourcesFromBrowserButStoresThem() throws Exception {
        SseStreamingContext context = createContext();

        context.onToken("{\"done\":true,\"answer\":\"휴학 신청은 8월 29일까지입니다.\","
                + "\"sources\":[{\"source\":\"휴학 안내.pdf\",\"content\":\"가나대학 휴학 청크 본문\"}]}");

        verify(persistenceService).completeMessage(eq(MESSAGE_ID), eq(SESSION_ID), any(), any(),
                eq("[{\"source\":\"휴학 안내.pdf\",\"content\":\"가나대학 휴학 청크 본문\"}]"), eq(false));
        ArgumentCaptor<SseEmitter.SseEventBuilder> events = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter).send(events.capture());
        String done = dataOf(events.getValue());
        assertTrue(done.contains("\"answer\":\"휴학 신청은 8월 29일까지입니다.\""), done);
        assertFalse(done.contains("sources") || done.contains("청크 본문"), done);
    }

    @Test
    @DisplayName("거절 문장만 나간 답은 못 답한 질문으로 표시해 저장하고, 일부만 없는 답은 표시하지 않음")
    void onToken_marksRefusalOnlyAnswer() {
        SseStreamingContext refusal = createContext();
        refusal.onToken("{\"done\":true,\"answer\":\"학교 홈페이지 안내에서 찾지 못했습니다.\",\"sources\":[]}");
        verify(persistenceService).completeMessage(MESSAGE_ID, SESSION_ID, "학교 홈페이지 안내에서 찾지 못했습니다.",
                "학교 홈페이지 안내에서 찾지 못했습니다.", "[]", true);

        SseStreamingContext partial = createContext();
        partial.onToken("{\"done\":true,\"answer\":\"통학버스는 20분 앞당겨 운행됩니다. 요금은 학교 홈페이지 안내에서 찾지 못했습니다.\","
                + "\"sources\":[]}");
        verify(persistenceService).completeMessage(eq(MESSAGE_ID), eq(SESSION_ID),
                eq("통학버스는 20분 앞당겨 운행됩니다. 요금은 학교 홈페이지 안내에서 찾지 못했습니다."), any(), any(), eq(false));
    }

    @Test
    @DisplayName("done 이벤트에 답 속 링크와 그 자리를 담음")
    void onToken_sendsAnswerLinks() throws Exception {
        SseStreamingContext context = createContext();

        context.onToken("{\"done\":true,\"answer\":\"신청은 https://www.ganada.ac.kr/form에서 합니다.\",\"sources\":[]}");

        ArgumentCaptor<SseEmitter.SseEventBuilder> events = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter).send(events.capture());
        String done = dataOf(events.getValue());
        assertTrue(done.contains("\"links\":[{\"start\":4,\"end\":33,\"url\":\"https://www.ganada.ac.kr/form\"}]"), done);
    }

    @Test
    @DisplayName("출력 상한에 걸린 답(done_reason=length)만 끊긴 답으로 표시함")
    void onToken_marksAnswerCutAtOutputCap() throws Exception {
        createContext().onToken("{\"done\":true,\"answer\":\"편입은 원서 접수 뒤 서류를\",\"sources\":[],"
                + "\"trace\":{\"prompt\":\"P\",\"generation\":{\"done_reason\":\"length\",\"eval_count\":512}}}");
        verify(persistenceService).markTruncated(MESSAGE_ID);
    }

    @Test
    @DisplayName("제대로 끝난 답(done_reason=stop)과 종료 이유가 없는 답은 끊긴 답으로 표시하지 않음")
    void onToken_doesNotMarkFinishedAnswer() throws Exception {
        createContext().onToken("{\"done\":true,\"answer\":\"평일 9시부터입니다.\",\"sources\":[],"
                + "\"trace\":{\"prompt\":\"P\",\"generation\":{\"done_reason\":\"stop\"}}}");
        createContext().onToken("{\"done\":true,\"answer\":\"평일 9시부터입니다.\",\"sources\":[],"
                + "\"trace\":{\"prompt\":\"P\"}}");
        createContext().onToken("{\"done\":true,\"answer\":\"평일 9시부터입니다.\",\"sources\":[]}");
        verify(persistenceService, never()).markTruncated(any());
    }

    @Test
    @DisplayName("처리 기록 저장이 실패해도 done 이벤트를 보내고 스트림을 정상 종료함")
    void onToken_whenTraceSaveFails_stillCompletesStream() throws Exception {
        SseStreamingContext context = createContext();
        doThrow(new RuntimeException("db down")).when(persistenceService).saveTrace(any(), any());

        context.onToken("{\"done\":true,\"answer\":\"휴학 신청은 8월 29일까지입니다.\",\"sources\":[],"
                + "\"trace\":{\"prompt\":\"P\"}}");

        verify(persistenceService).completeMessage(eq(MESSAGE_ID), eq(SESSION_ID), any(), any(), any(), anyBoolean());
        ArgumentCaptor<SseEmitter.SseEventBuilder> events = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter).send(events.capture());
        String sent = dataOf(events.getValue());
        assertTrue(sent.contains("\"done\":true") && !sent.contains("error"), sent);  // 오류 이벤트가 아닌 정상 done
        verify(emitter).complete();
    }

    @Test
    @DisplayName("처리 기록이 없는 done 이벤트(옛 AI 서버)는 기록을 저장하지 않음")
    void onToken_withoutTrace_savesNoTrace() {
        SseStreamingContext context = createContext();

        context.onToken("{\"done\":true,\"answer\":\"검색 결과가 없습니다.\",\"sources\":[]}");

        verify(persistenceService, never()).saveTrace(any(), any());
    }

    @Test
    @DisplayName("upstream 오류 발생 시 안전 오류 답변을 저장하고 스트림을 종료함")
    void onUpstreamError_savesSafeErrorAnswerAndDisposesSubscription() throws Exception {
        Disposable subscription = mock(Disposable.class);
        SseStreamingContext context = createContext();
        context.attachSubscription(subscription);

        context.onUpstreamError(new RuntimeException("boom"));

        verify(subscription).dispose();
        verify(persistenceService).completeMessage(
                MESSAGE_ID,
                SESSION_ID,
                SseStreamingContext.UPSTREAM_ERROR_MESSAGE,
                SseStreamingContext.UPSTREAM_ERROR_MESSAGE,
                "[]",
                false
        );
        verify(persistenceService, never()).savePartialAnswer(any(), any());
        verify(emitter).send(any(SseEmitter.SseEventBuilder.class));
        verify(emitter).complete();
    }

    @Test
    @DisplayName("깨진 JSON 수신 시 안전 오류 답변을 저장하고 스트림을 종료함")
    void onToken_withMalformedJson_savesSafeErrorAnswerAndDisposesSubscription() throws Exception {
        Disposable subscription = mock(Disposable.class);
        SseStreamingContext context = createContext();
        context.attachSubscription(subscription);

        context.onToken("{bad json");

        verify(subscription).dispose();
        verify(persistenceService).completeMessage(
                MESSAGE_ID,
                SESSION_ID,
                SseStreamingContext.STREAM_ERROR_MESSAGE,
                SseStreamingContext.STREAM_ERROR_MESSAGE,
                "[]",
                false
        );
        verify(persistenceService, never()).savePartialAnswer(any(), any());
        verify(emitter).send(any(SseEmitter.SseEventBuilder.class));
        verify(emitter).complete();
    }

    @Test
    @DisplayName("표가 든 출처를 인용한 답: 답을 먼저 저장하고, 스트림 스레드가 아닌 곳에서 표를 조회한 뒤 done 이벤트에 표를 담는다")
    void onToken_withTable_looksUpOffStreamThreadAndSendsTable() throws Exception {
        givenTableDocument();
        when(fastApiClient.getDocumentTable(5L, 7)).thenReturn(tableResponse());
        SseStreamingContext context = createContext();

        context.onToken(DONE_WITH_TABLE);

        verify(persistenceService).completeMessage(any(), any(), eq("아래 표에서 확인하세요."), any(), any(), eq(false));
        verify(fastApiClient, never()).getDocumentTable(any(), anyInt());
        verify(emitter, never()).send(any(SseEmitter.SseEventBuilder.class));

        tableTasks.forEach(Runnable::run);

        ArgumentCaptor<SseEmitter.SseEventBuilder> sent = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter).send(sent.capture());
        String done = dataOf(sent.getValue());
        assertTrue(done.contains("\"done\":true"));
        assertTrue(done.contains("\"title\":\"2027학년도 계열별 등록금\""));
        assertTrue(done.contains("|공학|380만원|"));
        verify(emitter).complete();
    }

    @Test
    @DisplayName("붙일 표가 없는 표 안내 답: 흐른 표 안내 문장을 done 이벤트의 거절 문장과 정해 둔 안내로 바꾸고 못 답한 질문으로 저장한다")
    void onToken_pointerWithoutTable_replacedByRefusalInDone() throws Exception {
        SseStreamingContext context = createContext();
        String raw = "아래 표에서 확인하세요.\n\n[출처 1]";

        context.onToken("{\"token\":\"아래 표에서 확인하세요.\"}");
        context.onToken("{\"done\":true,\"answer\":\"아래 표에서 확인하세요.\\n\\n[출처 1]\","
                + "\"sources\":[{\"document_id\":\"5\",\"table_numbers\":[]}]}");

        verify(persistenceService).completeMessage(eq(MESSAGE_ID), eq(SESSION_ID), eq("학교 홈페이지 안내에서 찾지 못했습니다."),
                eq(raw), any(), eq(true));
        verify(fastApiClient, never()).getDocumentTable(any(), anyInt());
        ArgumentCaptor<SseEmitter.SseEventBuilder> sent = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter, times(2)).send(sent.capture());
        assertTrue(dataOf(sent.getAllValues().get(0)).contains("아래 표에서 확인하세요."));
        JsonNode done = objectMapper.readTree(dataOf(sent.getAllValues().get(1)).replaceFirst("^data:", "").strip());
        assertEquals("학교 홈페이지 안내에서 찾지 못했습니다.", done.get("answer").asText());
        assertEquals("교내 전화번호 안내", done.at("/guidance/contactLabel").asText());
        assertEquals(0, done.get("references").size());
        assertEquals(0, done.get("tables").size());
        verify(emitter).complete();
    }

    @Test
    @DisplayName("다른 해 판: 질문에 적힌 해의 표를 done 이벤트에 담고 참고한 문서도 그 판의 문서로 맞춘다")
    void onToken_withEdition_usesQuestionYearAndMatchesReferences() throws Exception {
        Document current = givenTableDocument();
        Document past = tableDocument(4L, "가나대학 2026 등록금 안내", 2026);
        when(documentRepository.findAllById(any())).thenAnswer(invocation -> {
            Collection<?> ids = invocation.getArgument(0);
            return List.of(current, past).stream().filter(document -> ids.contains(document.getId())).toList();
        });
        when(documentRepository.findAllByGroupKeyAndIsActiveTrueAndAcademicYearNotNullOrderByAcademicYearDescIdAsc("등록금"))
                .thenReturn(List.of(current, past));
        FastApiDocumentTablesResponse.Summary summary =
                new FastApiDocumentTablesResponse.Summary(7, "", List.of("|계열|등록금|", "|---|---|"));
        when(fastApiClient.getDocumentTables(any()))
                .thenReturn(new FastApiDocumentTablesResponse(null, List.of(summary), null));
        when(fastApiClient.getDocumentTable(any(), anyInt())).thenReturn(tableResponse());
        SseStreamingContext context = createContext("2026학년도 등록금 얼마예요?");

        context.onToken(DONE_WITH_TABLE);
        tableTasks.forEach(Runnable::run);

        verify(fastApiClient).getDocumentTable(4L, 7);
        ArgumentCaptor<SseEmitter.SseEventBuilder> sent = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter).send(sent.capture());
        JsonNode done = objectMapper.readTree(dataOf(sent.getValue()).replaceFirst("^data:", "").strip());
        assertEquals("가나대학 2026 등록금 안내", done.at("/references/0/title").asText());
        assertEquals(1, done.get("references").size());
        assertEquals(2, done.at("/tables/0/editions").size());
    }

    @Test
    @DisplayName("표 조회가 실패해도 표 없이 done 이벤트를 보낸다")
    void onToken_whenTableLookupFails_sendsDoneWithoutTable() throws Exception {
        givenTableDocument();
        when(fastApiClient.getDocumentTable(5L, 7)).thenThrow(new CustomException(ErrorCode.FASTAPI_TIMEOUT));
        SseStreamingContext context = createContext();

        context.onToken(DONE_WITH_TABLE);
        tableTasks.forEach(Runnable::run);

        ArgumentCaptor<SseEmitter.SseEventBuilder> sent = ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
        verify(emitter).send(sent.capture());
        String done = dataOf(sent.getValue());
        assertTrue(done.contains("아래 표에서 확인하세요."));
        assertTrue(done.contains("\"tables\":[]"));
    }

    @Test
    @DisplayName("표를 조회하는 사이 AI 서버 연결이 끊겨도 오류를 보내지 않고, 브라우저가 떠났으면 아무것도 보내지 않는다")
    void whileLookingUpTable_upstreamErrorAndDisconnectAreQuiet() throws Exception {
        givenTableDocument();
        when(fastApiClient.getDocumentTable(5L, 7)).thenReturn(tableResponse());
        SseStreamingContext context = createContext();

        context.onToken(DONE_WITH_TABLE);
        context.onUpstreamError(new RuntimeException("closed"));
        context.onClientDisconnect();
        tableTasks.forEach(Runnable::run);

        verify(emitter, never()).send(any(SseEmitter.SseEventBuilder.class));
        verify(persistenceService, never()).savePartialAnswer(any(), any());
    }

    private Document givenTableDocument() {
        Document document = tableDocument(5L, "가나대학 등록금 안내", 2027);
        when(documentRepository.findAllById(any())).thenReturn(List.of(document));
        when(documentRepository.findByIdAndIsActiveTrue(5L)).thenReturn(Optional.of(document));
        return document;
    }

    private static Document tableDocument(Long id, String title, int academicYear) {
        Document document = Document.create(null, null, "f-" + id, "등록금.pdf", 10L, "application/pdf",
                new DocumentSource(null, null, null, academicYear), null);
        ReflectionTestUtils.setField(document, "id", id);
        document.applyOrigin(new DocumentOrigin("www", "학교", "등록(13)", title, null, null));
        document.applyEdition(new DocumentEdition("등록금", false));
        return document;
    }

    private static FastApiDocumentTableResponse tableResponse() {
        List<String> header = List.of("|계열|등록금|", "|---|---|");
        return new FastApiDocumentTableResponse(5L, 7, new FastApiDocumentTableResponse.Table("Ⅰ. 등록금 > 1. 계열별 등록금",
                2027, "raw", header, List.of(header.get(0), header.get(1), "|공학|380만원|"), List.of("※ 입학금 별도")), null);
    }

    private static String dataOf(SseEmitter.SseEventBuilder event) {
        return event.build().stream().map(part -> String.valueOf(part.getData())).collect(java.util.stream.Collectors.joining());
    }

    private SseStreamingContext createContext() {
        return createContext("가나대학 등록금 얼마예요?");
    }

    private SseStreamingContext createContext(String question) {
        when(sourceDocumentMetadataEnricher.enrich(any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        return new SseStreamingContext(
                emitter,
                MESSAGE_ID,
                SESSION_ID,
                question,
                objectMapper,
                persistenceService,
                sourceDocumentMetadataEnricher,
                new ScreenAnswerMaker(documentRepository, "학교 홈페이지 안내에서 찾지 못했습니다.",
                        "학과, 학년도, 학기를 넣어 다시 질문하기", "교내 전화번호 안내", "https://www.ganada.ac.kr/phone",
                        "아래 표에서 확인하세요."),
                answerTableLoader
        );
    }
}

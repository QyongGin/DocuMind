package com.documind.documind.domain.chat;

import com.documind.documind.domain.admin.PromptConfigService;
import com.documind.documind.domain.auth.User;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiQueryResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 질의응답 비즈니스 로직.
 * 세션 관리, FastAPI 호출, 메시지 저장, 채팅 이력 조회와 삭제를 담당한다.
 */
// @RequiredArgsConstructor: final 필드를 인자로 받는 생성자를 자동 생성 (Lombok)
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatService {

    private static final int SESSION_TITLE_MAX_LENGTH = 50;
    // 싫어요 점수(ChatFeedback.score). 관리자 '확인할 질문' 목록이 센다
    private static final Byte DISLIKE_SCORE = -1;

    private final ChatSessionRepository chatSessionRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final ChatFeedbackRepository chatFeedbackRepository;
    private final ChatMessageTraceRepository chatMessageTraceRepository;
    private final ChatStreamPersistenceService chatStreamPersistenceService;
    private final SourceDocumentMetadataEnricher sourceDocumentMetadataEnricher;
    private final ScreenAnswerMaker screenAnswerMaker;
    private final AnswerTableLoader answerTableLoader;
    private final PromptConfigService promptConfigService;
    private final FastApiClient fastApiClient;
    private final EntityManager entityManager;
    // Spring Boot가 자동 설정한 ObjectMapper 빈을 주입해 Jackson 전역 설정을 공유
    private final ObjectMapper objectMapper;

    @Value("${chat.default-top-k:3}")
    private int defaultTopK;

    /**
     * 일반 질의응답을 처리하고 질문·답변·출처를 채팅 이력에 저장한다.
     *
     * @param request 질문, 비로그인 세션 키, 검색 Top-K를 포함한 요청
     * @param userId 로그인 사용자 ID. null이면 sessionKey 기반 비로그인 세션으로 저장한다.
     * @return FastAPI 답변과 출처를 포함한 채팅 응답
     */
    @Transactional
    public ChatResponse chat(ChatRequest request, Long userId) {
        // 1. 세션 조회 또는 신규 생성
        // 로그인 사용자는 userId 소유 세션을 새로 만들고, 비로그인은 sessionKey 기준 세션을 재사용한다.
        ChatSession session = getOrCreateSession(request.getQuestion(), userId, request.getSessionKey());

        // 2. 메시지를 question만 먼저 저장 (answer는 LLM 응답 후 채움)
        ChatMessage message = ChatMessage.create(session, request.getQuestion());
        chatMessageRepository.save(message);

        // 3. FastAPI RAG 파이프라인 호출
        int topK = request.getTopK() != null ? request.getTopK() : defaultTopK;
        String systemPrompt = promptConfigService.getCurrent().getSystemPrompt();
        FastApiQueryResponse fastApiResponse = fastApiClient.query(request.getQuestion(), topK, systemPrompt);
        List<Map<String, Object>> enrichedSources = sourceDocumentMetadataEnricher.enrich(fastApiResponse.getSources());
        // 화면용 답(ADR-0051): 출처 번호를 지우고 답이 쓴 근거로 참고한 문서를, 거절 문장만 있으면 정해 둔 안내를 만든다
        ScreenAnswer screenAnswer = screenAnswerMaker.make(fastApiResponse.getAnswer(), enrichedSources);

        // 4. sources 리스트를 JSON 문자열로 직렬화해 chat_messages.source_docs에 저장
        String sourceDocsJson = serializeSources(enrichedSources);

        // 5. 메시지에 화면용 답·모델 원문·sourceDocs를 채움. @Transactional dirty checking으로 자동 UPDATE
        message.complete(screenAnswer.text(), fastApiResponse.getAnswer(), sourceDocsJson, screenAnswer.refusedOnly());
        if (screenAnswer.pointerWithoutTable()) {
            log.info("붙일 표가 없는 표 안내 답을 거절 문장으로 바꿈. messageId={}", message.getId());
        }

        // 출력 상한에 걸려 끊긴 답은 표시해 둔다(#404). 아래 세션 시각 갱신이 영속성 컨텍스트를 비우므로 그 전에 표시한다
        if (fastApiResponse.getTrace() != null
                && GenerationEnd.truncated(objectMapper.valueToTree(fastApiResponse.getTrace()))) {
            log.info("출력 상한에 걸려 끊긴 답. messageId={}", message.getId());
            message.markTruncated();
        }

        // 6. 세션의 마지막 활동 시각 갱신. 사이드바 목록의 최신 활동 순 정렬에 사용
        chatSessionRepository.updateUpdatedAt(session.getId(), LocalDateTime.now());

        AnswerTables tables = answerTableLoader.load(screenAnswer.tableRefs(), request.getQuestion());

        // 7. 처리 기록(ADR-0052)을 답과 같은 트랜잭션에 저장한다
        saveTrace(message.getId(), fastApiResponse.getTrace());

        return ChatResponse.builder()
                .sessionId(session.getId())
                .messageId(message.getId())
                .answer(screenAnswer.text())
                .references(screenAnswerMaker.references(screenAnswer, tables))
                .guidance(screenAnswer.guidance())
                .links(screenAnswer.links())
                .tables(tables.tables())
                .build();
    }

    /**
     * 세션 목록을 조회한다.
     * 로그인 사용자는 userId 기반 전체 목록, 비로그인은 sessionKey 기반 단일 세션을 반환한다.
     */
    @Transactional(readOnly = true)
    public List<ChatSessionSummaryResponse> getSessions(Long userId, String sessionKey) {
        List<ChatSession> sessions;
        if (userId != null) {
            sessions = chatSessionRepository.findByUserIdOrderByUpdatedAtDesc(userId);
        } else if (sessionKey != null) {
            // 비로그인은 sessionKey가 unique이므로 최대 1개. List 형식으로 통일해 클라이언트 처리 단순화
            sessions = chatSessionRepository.findBySessionKey(sessionKey)
                    .map(List::of)
                    .orElse(List.of());
        } else {
            return List.of();
        }
        return sessions.stream()
                .map(s -> ChatSessionSummaryResponse.builder()
                        .sessionId(s.getId())
                        .title(s.getTitle())
                        .createdAt(s.getCreatedAt())
                        .updatedAt(s.getUpdatedAt())
                        .build())
                .toList();
    }

    /**
     * 세션 상세 정보와 시간순 메시지 목록을 조회한다.
     * 소유권 검증 실패 시 세션 존재 여부를 노출하지 않도록 404로 처리한다.
     */
    @Transactional(readOnly = true)
    public ChatSessionDetailResponse getSessionDetail(Long sessionId, Long userId, String sessionKey) {
        ChatSession session = resolveSession(sessionId, userId, sessionKey);

        List<ChatMessage> messages = chatMessageRepository.findByChatSessionIdOrderByCreatedAtAsc(sessionId);
        Map<Long, Byte> feedbackScores = loadFeedbackScores(messages);

        AnswerTableLoader.Batch tableBatch = answerTableLoader.newBatch();
        List<ChatMessageResponse> messageResponses = messages
                .stream()
                .map(m -> toMessageResponse(m, feedbackScores.get(m.getId()), tableBatch))
                .toList();

        return ChatSessionDetailResponse.builder()
                .sessionId(session.getId())
                .title(session.getTitle())
                .createdAt(session.getCreatedAt())
                .messages(messageResponses)
                .build();
    }

    /**
     * 세션과 소속 메시지를 삭제한다.
     * FK 위반을 피하기 위해 피드백·처리 기록, 메시지, 세션 순으로 지운다.
     */
    @Transactional
    public void deleteSession(Long sessionId, Long userId, String sessionKey) {
        resolveSession(sessionId, userId, sessionKey);
        chatFeedbackRepository.deleteByChatSessionId(sessionId);
        chatMessageTraceRepository.deleteByChatSessionId(sessionId);
        chatMessageRepository.deleteByChatSessionId(sessionId);
        chatSessionRepository.deleteById(sessionId);
    }

    /**
     * 답변 메시지에 대한 피드백을 등록하거나 수정한다.
     * 로그인 사용자는 userId로, 비로그인 사용자는 sessionKey로 메시지 소유권을 검증한다.
     *
     * @param messageId 피드백 대상 메시지 ID
     * @param userId 로그인 사용자 ID. 비로그인이면 null
     * @param sessionKey 비로그인 세션 키
     * @param request 피드백 점수 요청
     * @return 저장된 피드백 정보
     */
    @Transactional
    public ChatFeedbackResponse updateFeedback(
            Long messageId,
            Long userId,
            String sessionKey,
            ChatFeedbackRequest request
    ) {
        ChatMessage message = resolveMessage(messageId, userId, sessionKey);
        byte score = request.normalizedScore();

        ChatFeedback feedback = chatFeedbackRepository.findByChatMessageId(messageId)
                .map(existingFeedback -> {
                    existingFeedback.updateScore(score);
                    return existingFeedback;
                })
                .orElseGet(() -> chatFeedbackRepository.save(ChatFeedback.create(message, score)));

        return ChatFeedbackResponse.from(feedback);
    }

    // sessionId + (userId 또는 sessionKey)로 소유권을 검증하고 세션을 반환.
    // 세션 존재 여부 노출을 막기 위해 소유권 불일치도 CHAT_SESSION_NOT_FOUND로 처리한다.
    private ChatSession resolveSession(Long sessionId, Long userId, String sessionKey) {
        if (userId != null) {
            return chatSessionRepository.findByIdAndUserId(sessionId, userId)
                    .orElseThrow(() -> new CustomException(ErrorCode.CHAT_SESSION_NOT_FOUND));
        }
        if (sessionKey != null) {
            return chatSessionRepository.findByIdAndSessionKey(sessionId, sessionKey)
                    .orElseThrow(() -> new CustomException(ErrorCode.CHAT_SESSION_NOT_FOUND));
        }
        throw new CustomException(ErrorCode.CHAT_SESSION_NOT_FOUND);
    }

    // messageId + (userId 또는 sessionKey)로 소유권을 검증하고 메시지를 반환.
    private ChatMessage resolveMessage(Long messageId, Long userId, String sessionKey) {
        if (userId != null) {
            return chatMessageRepository.findByIdAndUserId(messageId, userId)
                    .orElseThrow(() -> new CustomException(ErrorCode.CHAT_MESSAGE_NOT_FOUND));
        }
        if (sessionKey != null) {
            return chatMessageRepository.findByIdAndSessionKey(messageId, sessionKey)
                    .orElseThrow(() -> new CustomException(ErrorCode.CHAT_MESSAGE_NOT_FOUND));
        }
        throw new CustomException(ErrorCode.CHAT_MESSAGE_NOT_FOUND);
    }

    // 세션 상세 메시지 목록에 붙일 피드백 점수를 messageId 기준 Map으로 변환한다.
    private Map<Long, Byte> loadFeedbackScores(List<ChatMessage> messages) {
        List<Long> messageIds = messages.stream()
                .map(ChatMessage::getId)
                .toList();
        if (messageIds.isEmpty()) {
            return Map.of();
        }
        return chatFeedbackRepository.findByChatMessageIdIn(messageIds)
                .stream()
                .collect(java.util.stream.Collectors.toMap(
                        feedback -> feedback.getChatMessage().getId(),
                        ChatFeedback::getScore
                ));
    }

    // sourceDocs JSON 문자열을 역직렬화. null이거나 파싱 실패 시 빈 리스트로 폴백
    private List<Map<String, Object>> deserializeSources(String sourceDocs) {
        if (sourceDocs == null || sourceDocs.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(sourceDocs, new TypeReference<>() {});
        } catch (JsonProcessingException e) {
            log.error("sourceDocs 역직렬화 실패. 빈 리스트로 폴백합니다.", e);
            return List.of();
        }
    }

    // 로그인 사용자는 질문마다 새 세션을 만든다. 현재 프론트는 기존 세션에 후속 질문을 붙이는 sessionId를 보내지 않는다.
    // 비로그인 사용자는 sessionKey로 기존 세션을 찾거나, 없으면 새 세션을 생성해 반환한다.
    // 동일 sessionKey 동시 요청 시 unique 충돌이 발생할 수 있으므로
    // DataIntegrityViolationException을 잡아 먼저 저장된 세션을 재조회한다.
    private ChatSession getOrCreateSession(String question, Long userId, String sessionKey) {
        String title = createSessionTitle(question);

        if (userId != null) {
            User user = entityManager.getReference(User.class, userId);
            return chatSessionRepository.save(ChatSession.create(user, null, title));
        }

        if (sessionKey != null) {
            Optional<ChatSession> existing = chatSessionRepository.findBySessionKey(sessionKey);
            if (existing.isPresent()) {
                return existing.get();
            }
        }
        try {
            return chatSessionRepository.save(ChatSession.create(null, sessionKey, title));
        } catch (DataIntegrityViolationException e) {
            // 동일 sessionKey로 동시 요청이 INSERT를 시도한 경우 먼저 저장된 세션을 반환
            return chatSessionRepository.findBySessionKey(sessionKey)
                    .orElseThrow(() -> e);
        }
    }

    // 질문 원문을 세션 목록에 표시할 짧은 제목으로 변환한다.
    private String createSessionTitle(String question) {
        String trimmedQuestion = question.trim();
        if (trimmedQuestion.length() <= SESSION_TITLE_MAX_LENGTH) {
            return trimmedQuestion;
        }
        return trimmedQuestion.substring(0, SESSION_TITLE_MAX_LENGTH);
    }

    /**
     * 관리자 개발자 모드의 답 하나 정보를 조회한다(ADR-0050 결정 6, ADR-0052).
     * 처리 기록은 보관 기간이 지났거나 기록이 없던 답이면 null이다. 원문 답과 근거 후보는 대화 기록에서 읽는다.
     *
     * @param messageId 답(메시지) ID
     * @return 원문 답, 화면 처리 내역, 근거 후보, 처리 기록
     */
    @Transactional(readOnly = true)
    public ChatDevInfoResponse getDevInfo(Long messageId) {
        ChatMessage message = chatMessageRepository.findById(messageId)
                .orElseThrow(() -> new CustomException(ErrorCode.CHAT_MESSAGE_NOT_FOUND));
        List<Map<String, Object>> sources = deserializeSources(message.getSourceDocs());
        ScreenAnswer screenAnswer = screenAnswerOf(message, sources);
        Map<String, Object> trace = chatMessageTraceRepository.findById(messageId)
                .map(messageTrace -> deserializeTrace(messageId, messageTrace.getTrace()))
                .orElse(null);
        return new ChatDevInfoResponse(
                message.getId(),
                message.getQuestion(),
                message.getCreatedAt(),
                rawAnswerOf(message),
                screenAnswer == null ? null : screenAnswer.text(),
                screenAnswer == null ? List.of() : screenAnswer.citedSources(),
                screenAnswer != null && screenAnswer.refusedOnly(),
                screenAnswer != null && screenAnswer.workingLinesRemoved(),
                screenAnswer != null && screenAnswer.pointerWithoutTable(),
                screenAnswer == null ? List.of() : answerTableLoader.load(screenAnswer.tableRefs(), message.getQuestion()).lookups(),
                sources,
                trace
        );
    }

    /**
     * 답에 붙은 표를 다른 해 판으로 바꿔 받는다(#299). 새 질문도 모델 호출도 없다.
     * 로그인 사용자는 userId로, 비로그인 사용자는 sessionKey로 답의 소유권을 확인하고, 그 답에서 고를 수 있는 표만 준다.
     *
     * @param messageId  답(메시지) ID
     * @param userId     로그인 사용자 ID. 비로그인이면 null
     * @param sessionKey 비로그인 세션 키
     * @param requested  고른 판의 문서 번호와 표 번호
     * @return 고른 판의 표
     * @throws CustomException 내 답이 아니면 CHAT_MESSAGE_NOT_FOUND, 그 답에서 고를 수 없는 표면 ANSWER_TABLE_NOT_FOUND
     */
    @Transactional(readOnly = true)
    public AnswerTable getAnswerTable(Long messageId, Long userId, String sessionKey, TableRef requested) {
        ChatMessage message = resolveMessage(messageId, userId, sessionKey);
        ScreenAnswer screenAnswer = screenAnswerOf(message, deserializeSources(message.getSourceDocs()));
        return Optional.ofNullable(screenAnswer)
                .flatMap(answer -> answerTableLoader.loadEdition(answer.tableRefs(), requested))
                .orElseThrow(() -> new CustomException(ErrorCode.ANSWER_TABLE_NOT_FOUND));
    }

    /**
     * 관리자 '확인할 질문' 목록(거절 문장만 나간 답, 싫어요를 받은 답, 끊긴 답의 질문)을 최근 것부터 한 쪽씩 조회한다(ADR-0052 결정 5).
     *
     * @param reason 거를 까닭. all은 모두, refused는 거절만, disliked는 싫어요만, truncated는 끊긴 답만
     * @param page   쪽 번호(0부터)
     * @param size   쪽 크기
     * @return 질문, 질문 시각, 까닭, 개발자 정보를 열 답 ID
     */
    @Transactional(readOnly = true)
    public UnansweredQuestionsResponse getUnansweredQuestions(String reason, int page, int size) {
        Page<ChatMessage> messages = chatMessageRepository.findToCheck(
                wants(reason, "refused"), wants(reason, "disliked"), wants(reason, "truncated"), DISLIKE_SCORE,
                PageRequest.of(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));
        // 이 쪽의 답 가운데 싫어요를 받은 답. 거절이면서 싫어요도 받은 답처럼 까닭이 여럿일 수 있다
        Set<Long> dislikedIds = chatFeedbackRepository
                .findByChatMessageIdIn(messages.stream().map(ChatMessage::getId).toList()).stream()
                .filter(feedback -> DISLIKE_SCORE.equals(feedback.getScore()))
                .map(feedback -> feedback.getChatMessage().getId())
                .collect(Collectors.toSet());
        List<UnansweredQuestionsResponse.Item> items = messages.stream()
                .map(message -> new UnansweredQuestionsResponse.Item(
                        message.getId(), message.getQuestion(), message.getCreatedAt(),
                        message.isRefused(), dislikedIds.contains(message.getId()), message.isTruncated()))
                .toList();
        return new UnansweredQuestionsResponse(items, messages.getTotalElements(), page, size);
    }

    // 거를 까닭이 all이거나 그 까닭이면 그 까닭의 답을 목록에 넣는다
    private static boolean wants(String reason, String kind) {
        return "all".equals(reason) || kind.equals(reason);
    }

    // 원문 칸이 생기기 전 메시지와 중단된 답은 저장한 답을 원문으로 쓴다
    private static String rawAnswerOf(ChatMessage message) {
        return message.getRawAnswer() != null ? message.getRawAnswer() : message.getAnswer();
    }

    // 기록을 다시 열어도 같은 모양: 저장한 모델 원문과 출처 목록으로 화면용 답을 다시 만든다(ADR-0051 결정 3)
    private ScreenAnswer screenAnswerOf(ChatMessage message, List<Map<String, Object>> sources) {
        String raw = rawAnswerOf(message);
        return raw == null ? null : screenAnswerMaker.make(raw, sources);
    }

    private ChatMessageResponse toMessageResponse(ChatMessage message, Byte feedbackScore,
                                                  AnswerTableLoader.Batch tableBatch) {
        List<Map<String, Object>> sources = deserializeSources(message.getSourceDocs());
        ScreenAnswer screenAnswer = screenAnswerOf(message, sources);
        AnswerTables tables = screenAnswer == null ? AnswerTables.EMPTY
                : tableBatch.load(screenAnswer.tableRefs(), message.getQuestion());
        return ChatMessageResponse.builder()
                .messageId(message.getId())
                .question(message.getQuestion())
                .answer(screenAnswer == null ? null : screenAnswer.text())
                .references(screenAnswer == null ? List.of()
                        : screenAnswerMaker.references(screenAnswer, tables))
                .guidance(screenAnswer == null ? null : screenAnswer.guidance())
                .links(screenAnswer == null ? List.of() : screenAnswer.links())
                .tables(tables.tables())
                .feedbackScore(feedbackScore)
                .createdAt(message.getCreatedAt())
                .build();
    }

    // 저장한 처리 기록 JSON을 읽는다. 깨진 기록은 없는 것으로 본다
    private Map<String, Object> deserializeTrace(Long messageId, String trace) {
        try {
            return objectMapper.readValue(trace, new TypeReference<>() {});
        } catch (JsonProcessingException e) {
            log.error("처리 기록 역직렬화 실패. messageId={}", messageId, e);
            return null;
        }
    }

    // 처리 기록(ADR-0052)을 저장한다. 옛 AI 서버처럼 기록이 없으면 저장하지 않는다
    private void saveTrace(Long messageId, Map<String, Object> trace) {
        if (trace == null) {
            return;
        }
        try {
            chatMessageTraceRepository.save(
                    ChatMessageTrace.of(messageId, objectMapper.writeValueAsString(trace), LocalDateTime.now()));
        } catch (JsonProcessingException e) {
            log.error("처리 기록 직렬화 실패. 저장하지 않습니다. messageId={}", messageId, e);
        }
    }

    // sources 리스트를 JSON 문자열로 변환. 직렬화 실패 시 빈 배열 문자열로 폴백
    private String serializeSources(List<Map<String, Object>> sources) {
        if (sources == null) {
            return "[]";
        }
        try {
            return objectMapper.writeValueAsString(sources);
        } catch (JsonProcessingException e) {
            log.error("sources 직렬화 실패. 빈 배열로 폴백합니다.", e);
            return "[]";
        }
    }

    /**
     * SSE 스트리밍 질의응답을 시작한다.
     *
     * @param command 사용자 질문, 소유자 식별 정보, 검색 개수, SSE emitter를 담은 요청 객체
     */
    public void streamChat(ChatStreamCommand command) {
        int resolvedTopK = command.topK() != null ? command.topK() : defaultTopK;

        ChatSession session = getOrCreateSession(command.question(), command.userId(), command.sessionKey());
        ChatMessage message = ChatMessage.create(session, command.question());
        chatMessageRepository.save(message);

        SseStreamingContext context = new SseStreamingContext(
                command.emitter(),
                message.getId(),
                session.getId(),
                command.question(),
                objectMapper,
                chatStreamPersistenceService,
                sourceDocumentMetadataEnricher,
                screenAnswerMaker,
                answerTableLoader
        );

        command.emitter().onCompletion(context::onClientDisconnect);
        command.emitter().onTimeout(context::onTimeout);
        command.emitter().onError(context::onEmitterError);

        try {
            String systemPrompt = promptConfigService.getCurrent().getSystemPrompt();
            Disposable subscription = fastApiClient.streamQuery(command.question(), resolvedTopK, systemPrompt)
                    .subscribe(context::onToken, context::onUpstreamError);
            context.attachSubscription(subscription);
        } catch (Exception e) {
            context.onUpstreamError(e);
        }
    }
}

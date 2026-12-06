package com.documind.documind.global.infra.fastapi;

import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

// FastAPI 서버와 통신하는 HTTP 클라이언트
@Slf4j
// @Component: 스프링 빈으로 등록
@Component
public class FastApiClient {

    private static final Duration DEFAULT_REVIEW_TIMEOUT = Duration.ofSeconds(60);

    private final WebClient blockingWebClient;
    private final WebClient streamingWebClient;
    private final Duration responseTimeout;
    private final Duration tableTimeout;
    private final Duration reviewTimeout;

    /**
     * 묶음 후보 대기를 기본값(60초)으로 만든다.
     *
     * @param blockingWebClient  응답을 한 번에 받는 WebClient
     * @param streamingWebClient SSE 스트림용 WebClient
     * @param responseTimeout    업로드, 다시 색인, 질의응답 대기
     * @param tableTimeout       표 조회와 짧은 관리 호출 대기
     */
    public FastApiClient(WebClient blockingWebClient, WebClient streamingWebClient,
                         Duration responseTimeout, Duration tableTimeout) {
        this(blockingWebClient, streamingWebClient, responseTimeout, tableTimeout, DEFAULT_REVIEW_TIMEOUT);
    }

    /**
     * FastAPI 클라이언트를 만든다.
     *
     * @param blockingWebClient  응답을 한 번에 받는 WebClient
     * @param streamingWebClient SSE 스트림용 WebClient
     * @param responseTimeout    업로드, 다시 색인, 질의응답 대기
     * @param tableTimeout       표 조회와 짧은 관리 호출(표 앞뒤 줄, 메타데이터 고치기, 표 소개 글 다시 만들기) 대기
     * @param reviewTimeout      묶음 후보 대기(문서 목록 전체를 읽어 표 조회보다 길다)
     */
    @Autowired
    public FastApiClient(
            @Qualifier("fastApiBlockingWebClient") WebClient blockingWebClient,
            @Qualifier("fastApiStreamingWebClient") WebClient streamingWebClient,
            @Value("${fastapi.response-timeout:180s}") Duration responseTimeout,
            @Value("${fastapi.table-timeout:10s}") Duration tableTimeout,
            @Value("${fastapi.review-timeout:60s}") Duration reviewTimeout
    ) {
        this.blockingWebClient = blockingWebClient;
        this.streamingWebClient = streamingWebClient;
        this.responseTimeout = responseTimeout;
        this.tableTimeout = tableTimeout;
        this.reviewTimeout = reviewTimeout;
    }

    // PDF 파일과 document_id를 FastAPI에 전송해 청킹·임베딩·저장을 요청
    public FastApiUploadResponse uploadDocument(MultipartFile file, Long documentId) {
        return uploadDocument(file, documentId, FastApiDocumentMetadata.EMPTY);
    }

    /**
     * 업로드 파일과 문서 메타데이터를 FastAPI에 전송해 청킹·임베딩·저장을 요청한다(동기 처리).
     *
     * @param file       업로드 파일
     * @param documentId MySQL documents PK
     * @param metadata   청크마다 넣을 문서 메타데이터
     * @return FastAPI 문서 처리 결과
     */
    public FastApiUploadResponse uploadDocument(MultipartFile file, Long documentId, FastApiDocumentMetadata metadata) {
        return uploadDocument(
                file.getResource(),
                Objects.requireNonNullElse(file.getOriginalFilename(), "upload"),
                documentId,
                metadata
        );
    }

    /**
     * 파일 Resource와 document_id를 FastAPI에 전송해 청킹·임베딩·저장을 요청한다.
     *
     * @param fileResource     FastAPI에 전달할 파일 Resource
     * @param originalFilename multipart filename으로 전달할 원본 파일명
     * @param documentId       MySQL documents PK
     * @return FastAPI 문서 처리 결과
     */
    public FastApiUploadResponse uploadDocument(Resource fileResource, String originalFilename, Long documentId) {
        return uploadDocument(fileResource, originalFilename, documentId, FastApiDocumentMetadata.EMPTY);
    }

    /**
     * 파일 Resource와 문서 메타데이터를 FastAPI에 전송해 청킹·임베딩·저장을 요청한다.
     *
     * <p>AI 서버가 422로 거절하면(암호·배포용 HWP 등) 응답의 이유 문장을 담은 DOCUMENT_UNREADABLE을 던진다.</p>
     *
     * @param fileResource     FastAPI에 전달할 파일 Resource
     * @param originalFilename multipart filename으로 전달할 원본 파일명
     * @param documentId       MySQL documents PK
     * @param metadata         청크마다 넣을 문서 메타데이터. 값이 없는 칸은 보내지 않는다
     * @return FastAPI 문서 처리 결과
     */
    public FastApiUploadResponse uploadDocument(
            Resource fileResource,
            String originalFilename,
            Long documentId,
            FastApiDocumentMetadata metadata
    ) {
        // MultipartBodyBuilder: multipart/form-data 파트를 생성하고 boundary는 WebClient가 자동 생성
        MultipartBodyBuilder body = new MultipartBodyBuilder();
        // Resource 기반 전송: 파일 전체를 힙에 올리지 않고 multipart writer가 스트리밍 처리한다
        body.part("file", fileResource)
                .filename(Objects.requireNonNullElse(originalFilename, "upload"));
        // FastAPI Form 필드는 문자열로 수신 후 int로 자동 변환함
        body.part("document_id", documentId.toString());
        addMetadataParts(body, metadata);

        try {
            FastApiUploadResponse response = blockingWebClient.post()
                    .uri("/documents")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(BodyInserters.fromMultipartData(body.build()))
                    .retrieve()
                    .bodyToMono(FastApiUploadResponse.class)
                    .block(responseTimeout);
            return Objects.requireNonNull(response, "FastAPI /documents 응답이 null입니다.");
        } catch (WebClientResponseException.ServiceUnavailable e) {
            log.warn("FastAPI /documents 서비스 불가. documentId={}", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_UNAVAILABLE);
        } catch (WebClientResponseException e) {
            // 422는 상태 코드 숫자로 본다(Spring 7에서 예외 이름이 UnprocessableEntity → UnprocessableContent로 바뀜)
            String reason = e.getStatusCode().value() == 422 ? unreadableReason(e) : null;
            if (reason == null) {
                // 422가 아니거나 detail이 문장이 아니면(요청 검증 오류 목록 등) 일반 실패로 둔다
                log.warn("FastAPI /documents 호출 실패. documentId={} status={}", documentId, e.getStatusCode(), e);
                throw new CustomException(ErrorCode.FASTAPI_UPLOAD_FAILED);
            }
            log.warn("FastAPI /documents 문서 거절. documentId={} reason={}", documentId, reason);
            throw new CustomException(ErrorCode.DOCUMENT_UNREADABLE, reason);
        } catch (WebClientRequestException e) {
            log.warn("FastAPI /documents 연결 실패. documentId={}", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_CONNECTION_FAILED);
        } catch (IllegalStateException e) {
            // .block(Duration) 타임아웃 시 Reactor가 IllegalStateException을 던진다
            log.warn("FastAPI /documents 응답 타임아웃. documentId={}", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_TIMEOUT);
        } catch (RuntimeException e) {
            log.warn("FastAPI /documents 호출 실패. documentId={}", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_UPLOAD_FAILED);
        }
    }

    /**
     * 질문을 FastAPI에 전송해 RAG 파이프라인 실행을 요청한다.
     *
     * @param question 사용자 질문
     * @param topK     검색할 유사 청크 수
     * @return FastAPI 질의응답 결과
     */
    public FastApiQueryResponse query(String question, int topK) {
        return query(question, topK, null);
    }

    /**
     * 질문과 관리자 시스템 프롬프트를 FastAPI에 전송해 RAG 파이프라인 실행을 요청한다.
     *
     * @param question     사용자 질문
     * @param topK         검색할 유사 청크 수
     * @param systemPrompt 관리자 프롬프트 설정. null이면 FastAPI 기본 프롬프트를 사용한다.
     * @return FastAPI 질의응답 결과
     */
    public FastApiQueryResponse query(String question, int topK, String systemPrompt) {
        FastApiQueryRequest queryRequest = FastApiQueryRequest.builder()
                .question(question)
                .topK(topK)
                .systemPrompt(systemPrompt)
                .includeTrace(true)
                .build();

        try {
            FastApiQueryResponse response = blockingWebClient.post()
                    .uri("/query")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(queryRequest)
                    .retrieve()
                    .bodyToMono(FastApiQueryResponse.class)
                    .block(responseTimeout);
            // FastAPI 응답이 null인 경우 명시적 예외로 변환
            return Objects.requireNonNull(response, "FastAPI /query 응답이 null입니다.");
        } catch (WebClientResponseException.ServiceUnavailable e) {
            log.warn("FastAPI /query 서비스 불가. topK={}", topK, e);
            throw new CustomException(ErrorCode.FASTAPI_UNAVAILABLE);
        } catch (WebClientRequestException e) {
            log.warn("FastAPI /query 연결 실패. topK={}", topK, e);
            throw new CustomException(ErrorCode.FASTAPI_CONNECTION_FAILED);
        } catch (IllegalStateException e) {
            // .block(Duration) 타임아웃 시 Reactor가 IllegalStateException을 던진다
            log.warn("FastAPI /query 응답 타임아웃. topK={}", topK, e);
            throw new CustomException(ErrorCode.FASTAPI_TIMEOUT);
        } catch (RuntimeException e) {
            log.warn("FastAPI /query 호출 실패. topK={}", topK, e);
            throw new CustomException(ErrorCode.FASTAPI_QUERY_FAILED);
        }
    }

    /**
     * ChromaDB에서 해당 document_id의 청크를 삭제하도록 FastAPI에 요청한다.
     * Spring Boot 논리 삭제와 쌍으로 호출되어 RAG 검색에서 해당 문서가 제외되도록 한다.
     *
     * @param documentId 삭제할 문서의 PK
     */
    public void deleteDocument(Long documentId) {
        try {
            blockingWebClient.delete()
                    .uri("/documents/{id}", documentId)
                    .retrieve()
                    .bodyToMono(Void.class)
                    .block(responseTimeout);
        } catch (WebClientResponseException.ServiceUnavailable e) {
            log.warn("FastAPI DELETE /documents/{} 서비스 불가", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_UNAVAILABLE);
        } catch (WebClientRequestException e) {
            log.warn("FastAPI DELETE /documents/{} 연결 실패", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_CONNECTION_FAILED);
        } catch (IllegalStateException e) {
            // .block(Duration) 타임아웃 시 Reactor가 IllegalStateException을 던진다
            log.warn("FastAPI DELETE /documents/{} 응답 타임아웃", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_TIMEOUT);
        } catch (RuntimeException e) {
            log.warn("FastAPI DELETE /documents/{} 호출 실패", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_DELETE_FAILED);
        }
    }

    /**
     * ChromaDB에 저장된 특정 문서의 청크 목록을 FastAPI에서 조회한다.
     *
     * @param documentId 조회할 문서의 PK
     * @return 청크 목록
     */
    public List<FastApiDocumentChunkResponse> listDocumentChunks(Long documentId) {
        try {
            FastApiDocumentChunksResponse response = blockingWebClient.get()
                    .uri("/documents/{id}/chunks", documentId)
                    .retrieve()
                    .bodyToMono(FastApiDocumentChunksResponse.class)
                    .block(responseTimeout);
            List<FastApiDocumentChunkResponse> chunks =
                    Objects.requireNonNull(response, "FastAPI /documents/{id}/chunks 응답이 null입니다.").getChunks();
            return chunks != null ? chunks : List.of();
        } catch (WebClientResponseException.ServiceUnavailable e) {
            log.warn("FastAPI GET /documents/{}/chunks 서비스 불가", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_UNAVAILABLE);
        } catch (WebClientRequestException e) {
            log.warn("FastAPI GET /documents/{}/chunks 연결 실패", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_CONNECTION_FAILED);
        } catch (IllegalStateException e) {
            // .block(Duration) 타임아웃 시 Reactor가 IllegalStateException을 던진다
            log.warn("FastAPI GET /documents/{}/chunks 응답 타임아웃", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_TIMEOUT);
        } catch (RuntimeException e) {
            log.warn("FastAPI GET /documents/{}/chunks 호출 실패", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_QUERY_FAILED);
        }
    }

    /**
     * 표 하나의 전체(머리글, 모든 행, 주석)를 FastAPI에서 조회한다.
     * 답에 덧붙이는 조회라 답 생성보다 짧은 시간(fastapi.table-timeout)만 기다린다.
     *
     * @param documentId  문서 번호
     * @param tableNumber 문서 안 표 번호
     * @return 표 조회 결과. 표가 없으면 table이 null이고 reason에 이유가 있다
     */
    public FastApiDocumentTableResponse getDocumentTable(Long documentId, int tableNumber) {
        return getWithinTableTimeout(FastApiDocumentTableResponse.class, "/documents/{id}/tables/{number}",
                documentId, tableNumber);
    }

    // 답에 붙일 표 조회. 실패를 다른 조회와 같은 ErrorCode로 바꾼다
    private <T> T getWithinTableTimeout(Class<T> type, String uri, Object... variables) {
        try {
            T response = blockingWebClient.get()
                    .uri(uri, variables)
                    .retrieve()
                    .bodyToMono(type)
                    .block(tableTimeout);
            return Objects.requireNonNull(response, () -> "FastAPI " + uri + " 응답이 null입니다.");
        } catch (WebClientResponseException.ServiceUnavailable e) {
            log.warn("FastAPI GET {} 서비스 불가. variables={}", uri, variables, e);
            throw new CustomException(ErrorCode.FASTAPI_UNAVAILABLE);
        } catch (WebClientRequestException e) {
            log.warn("FastAPI GET {} 연결 실패. variables={}", uri, variables, e);
            throw new CustomException(ErrorCode.FASTAPI_CONNECTION_FAILED);
        } catch (IllegalStateException e) {
            // .block(Duration) 타임아웃 시 Reactor가 IllegalStateException을 던진다
            log.warn("FastAPI GET {} 응답 타임아웃. variables={}", uri, variables, e);
            throw new CustomException(ErrorCode.FASTAPI_TIMEOUT);
        } catch (RuntimeException e) {
            log.warn("FastAPI GET {} 호출 실패. variables={}", uri, variables, e);
            throw new CustomException(ErrorCode.FASTAPI_QUERY_FAILED);
        }
    }

    /**
     * 문서의 표 목록(번호, 제목, 머리글)을 FastAPI에서 조회한다. 같은 종류 문서의 다른 해 판에서 같은 표를 찾는 데 쓴다.
     *
     * @param documentId 문서 번호
     * @return 표 목록. 읽지 못했으면 reason에 이유가 있다
     */
    public FastApiDocumentTablesResponse getDocumentTables(Long documentId) {
        return getWithinTableTimeout(FastApiDocumentTablesResponse.class, "/documents/{id}/tables", documentId);
    }

    /**
     * 대상 문서의 묶음 후보와 학년도 후보를 AI 서버에서 받는다(#345). 문서 목록 전체를 읽으므로 묶음 후보 대기(기본 60초)를 쓴다.
     *
     * @param documentId 대상 문서
     * @param catalog    견줄 문서 목록. 대상 문서를 꼭 넣는다
     * @return 묶음 후보 구성원, 학년도 후보, 약한 구성원
     * @throws CustomException 503이면 FASTAPI_UNAVAILABLE(색인의 원문을 못 읽음), 대상이 목록에 없는 404 등은 FASTAPI_QUERY_FAILED
     */
    public FastApiGroupCandidatesResponse findGroupCandidates(
            Long documentId, List<FastApiGroupCandidatesRequest.CatalogEntry> catalog) {
        FastApiGroupCandidatesRequest request = new FastApiGroupCandidatesRequest(documentId, catalog);
        return call("POST /review/group-candidates", reviewTimeout, () -> blockingWebClient.post()
                .uri("/review/group-candidates")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .retrieve()
                .bodyToMono(FastApiGroupCandidatesResponse.class));
    }

    /**
     * 문서의 표마다 표 머리와 앞뒤 줄(주석, 범례 후보)을 AI 서버에서 받는다(#345). 검색 제외 문서도 된다.
     *
     * @param documentId 문서 번호
     * @return 표마다 한 항목. 표가 없는 문서는 빈 목록(정상)
     * @throws CustomException 표 조각을 읽지 못한 503은 FASTAPI_UNAVAILABLE
     */
    public List<FastApiTableContext> getTableContext(Long documentId) {
        List<FastApiTableContext> tables = call("GET /documents/" + documentId + "/table-context", tableTimeout,
                () -> blockingWebClient.get()
                        .uri("/documents/{id}/table-context", documentId)
                        .retrieve()
                        .bodyToMono(new ParameterizedTypeReference<List<FastApiTableContext>>() {}));
        return List.copyOf(tables);
    }

    /**
     * 문서 하나의 색인 요약(컬렉션마다 항목 수, 메타데이터의 서로 다른 값, 검색 제외와 주석 대장 표시)을 받는다.
     * 색인에 없는 문서도 200이고 컬렉션 수가 모두 0이다.
     *
     * @param documentId 문서 번호
     * @return 색인 요약
     * @throws CustomException AI 서버 실패는 다른 관리 호출과 같은 ErrorCode
     */
    public FastApiIndexSummaryResponse getIndexSummary(Long documentId) {
        return call("GET /documents/" + documentId + "/index-summary", tableTimeout, () -> blockingWebClient.get()
                .uri("/documents/{id}/index-summary", documentId)
                .retrieve()
                .bodyToMono(FastApiIndexSummaryResponse.class));
    }

    /**
     * 문서의 색인 메타데이터(묶음 값, 학년도)만 고친다(#345). 글과 임베딩은 그대로다.
     * 학년도를 고쳤으면 표 소개 글 글자에도 학년도가 들어가므로 이어서 {@link #rebuildTableCards(List)}를 부른다.
     *
     * @param documentId 문서 번호
     * @param patch      보낼 칸. 보내지 않는 칸은 건드리지 않고 null로 보낸 칸은 지운다
     * @return 고친 항목 수. 0이면 색인에 그 문서가 없다
     * @throws IllegalArgumentException 고칠 칸이 없으면(AI 서버가 422로 거절하므로 부르지 않는다)
     */
    public FastApiMetadataPatchResponse patchMetadata(Long documentId, MetadataPatch patch) {
        if (patch == null || patch.isEmpty()) {
            throw new IllegalArgumentException("고칠 메타데이터 칸이 없습니다.");
        }
        // 본문을 직접 JSON 글로 만든다. null 칸을 빼는 코덱 설정이 있어도 「지움」이 그대로 간다
        String body = patch.toJson();
        return call("PATCH /documents/" + documentId + "/metadata", tableTimeout, () -> blockingWebClient.patch()
                .uri("/documents/{id}/metadata", documentId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .retrieve()
                .bodyToMono(FastApiMetadataPatchResponse.class));
    }

    /**
     * 문서들의 표 소개 글을 다시 만든다(학년도를 고친 뒤 부른다).
     *
     * @param documentIds 문서 번호들
     * @return 다시 만든 결과. 문서 하나라도 실패하면 status가 partial이고 failed에 있다
     * @throws IllegalArgumentException 목록이 비었으면(빈 본문은 AI 서버에서 색인된 모든 문서다)
     */
    public FastApiTableCardRebuildResponse rebuildTableCards(List<Long> documentIds) {
        if (documentIds == null || documentIds.isEmpty()) {
            throw new IllegalArgumentException("표 소개 글을 다시 만들 문서가 없습니다.");
        }
        Map<String, List<Long>> body = Map.of("document_ids", List.copyOf(documentIds));
        return call("POST /table-cards/rebuild", tableTimeout, () -> blockingWebClient.post()
                .uri("/table-cards/rebuild")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .retrieve()
                .bodyToMono(FastApiTableCardRebuildResponse.class));
    }

    // 관리 호출 하나. 실패를 다른 조회와 같은 ErrorCode로 바꾼다
    private <T> T call(String label, Duration timeout, Supplier<Mono<T>> request) {
        try {
            T response = request.get().block(timeout);
            return Objects.requireNonNull(response, () -> "FastAPI " + label + " 응답이 null입니다.");
        } catch (WebClientResponseException.ServiceUnavailable e) {
            log.warn("FastAPI {} 서비스 불가", label, e);
            throw new CustomException(ErrorCode.FASTAPI_UNAVAILABLE);
        } catch (WebClientRequestException e) {
            log.warn("FastAPI {} 연결 실패", label, e);
            throw new CustomException(ErrorCode.FASTAPI_CONNECTION_FAILED);
        } catch (IllegalStateException e) {
            // .block(Duration) 타임아웃 시 Reactor가 IllegalStateException을 던진다
            log.warn("FastAPI {} 응답 타임아웃", label, e);
            throw new CustomException(ErrorCode.FASTAPI_TIMEOUT);
        } catch (RuntimeException e) {
            log.warn("FastAPI {} 호출 실패", label, e);
            throw new CustomException(ErrorCode.FASTAPI_QUERY_FAILED);
        }
    }

    /**
     * FastAPI에서 진행 중인 문서 처리 progress를 조회한다.
     *
     * @param documentId 조회할 문서의 PK
     * @return 문서 처리 진행률
     */
    public FastApiDocumentProgressResponse getDocumentProgress(Long documentId) {
        try {
            FastApiDocumentProgressResponse response = blockingWebClient.get()
                    .uri("/documents/{id}/progress", documentId)
                    .retrieve()
                    .bodyToMono(FastApiDocumentProgressResponse.class)
                    .block(responseTimeout);
            return Objects.requireNonNull(response, "FastAPI /documents/{id}/progress 응답이 null입니다.");
        } catch (WebClientResponseException.ServiceUnavailable e) {
            log.warn("FastAPI GET /documents/{}/progress 서비스 불가", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_UNAVAILABLE);
        } catch (WebClientRequestException e) {
            log.warn("FastAPI GET /documents/{}/progress 연결 실패", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_CONNECTION_FAILED);
        } catch (IllegalStateException e) {
            // .block(Duration) 타임아웃 시 Reactor가 IllegalStateException을 던진다
            log.warn("FastAPI GET /documents/{}/progress 응답 타임아웃", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_TIMEOUT);
        } catch (RuntimeException e) {
            log.warn("FastAPI GET /documents/{}/progress 호출 실패", documentId, e);
            throw new CustomException(ErrorCode.FASTAPI_QUERY_FAILED);
        }
    }

    /**
     * FastAPI /query/stream SSE 엔드포인트를 구독한다.
     * ServerSentEvent 디코더가 SSE 포맷을 자동 파싱하므로 data 접두사 제거는 필요 없다.
     *
     * @param question 사용자 질문
     * @param topK     검색할 유사 청크 수
     * @return SSE data 필드 JSON 문자열 Flux
     */
    public Flux<String> streamQuery(String question, int topK) {
        return streamQuery(question, topK, null);
    }

    /**
     * FastAPI /query/stream SSE 엔드포인트를 관리자 시스템 프롬프트와 함께 구독한다.
     *
     * @param question     사용자 질문
     * @param topK         검색할 유사 청크 수
     * @param systemPrompt 관리자 프롬프트 설정. null이면 FastAPI 기본 프롬프트를 사용한다.
     * @return SSE data 필드 JSON 문자열 Flux
     */
    public Flux<String> streamQuery(String question, int topK, String systemPrompt) {
        return streamingWebClient.post()
                .uri("/query/stream")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(FastApiQueryRequest.builder()
                        .question(question)
                        .topK(topK)
                        .systemPrompt(systemPrompt)
                        .includeTrace(true)
                        .build())
                .retrieve()
                .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<String>>() {})
                .map(ServerSentEvent::data)
                .filter(data -> data != null && !data.isEmpty());
    }

    // 값이 있는 메타데이터만 multipart 파트로 붙인다. 이름은 FastAPI Form 인자와 같다
    private static void addMetadataParts(MultipartBodyBuilder body, FastApiDocumentMetadata metadata) {
        if (metadata == null) {
            return;
        }
        addPart(body, "ledger_id", metadata.ledgerId());
        addPart(body, "source_url", metadata.sourceUrl());
        addPart(body, "posted_at", metadata.postedAt());
        addPart(body, "academic_year", metadata.academicYear());
        addPart(body, "category_id", metadata.categoryId());
        addPart(body, "category", metadata.categoryName());
        // 참일 때만 보낸다. 보통 문서의 요청은 전과 같다
        addPart(body, "search_excluded", metadata.searchExcluded() ? Boolean.TRUE : null);
        // 값이 있을 때만 보낸다(#345). 없으면 요청이 전과 같다
        addPart(body, "group_key", blankToNull(metadata.groupKey()));
        addPart(body, "notes_ledger", blankToNull(metadata.notesLedgerJson()));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static void addPart(MultipartBodyBuilder body, String name, Object value) {
        if (value != null) {
            body.part(name, value.toString());
        }
    }

    // AI 서버 422 응답의 detail이 문장이면 돌려준다(화면에 보여도 되는 이유). 아니면 null
    private static String unreadableReason(WebClientResponseException e) {
        try {
            JsonNode detail = new ObjectMapper().readTree(e.getResponseBodyAsString()).path("detail");
            return detail.isTextual() && !detail.asText().isBlank() ? detail.asText() : null;
        } catch (JsonProcessingException parseError) {
            return null;
        }
    }
}

package com.documind.documind.global.infra.fastapi;

import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.util.unit.DataSize;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FastApiClientTest {

    private HttpServer server;
    private WebClient webClient;
    private FastApiClient fastApiClient;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.start();

        String baseUrl = "http://localhost:" + server.getAddress().getPort();
        webClient = WebClient.builder()
                .baseUrl(baseUrl)
                .build();
        fastApiClient = new FastApiClient(webClient, webClient, Duration.ofSeconds(3), Duration.ofSeconds(3));
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void uploadDocumentSendsMultipartRequest() throws IOException {
        AtomicReference<String> contentType = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();

        server.createContext("/documents", exchange -> {
            contentType.set(exchange.getRequestHeaders().getFirst(HttpHeaders.CONTENT_TYPE));
            requestBody.set(readBody(exchange));
            sendJson(exchange, "{\"status\":\"success\",\"filename\":\"sample.pdf\",\"chunks\":3}");
        });

        MockMultipartFile file = new MockMultipartFile(
                "file",
                "sample.pdf",
                MediaType.APPLICATION_PDF_VALUE,
                "pdf-content".getBytes(StandardCharsets.UTF_8)
        );

        FastApiUploadResponse response = fastApiClient.uploadDocument(file, 7L);

        assertEquals(3, response.getChunks());
        assertTrue(contentType.get().startsWith(MediaType.MULTIPART_FORM_DATA_VALUE));
        assertTrue(requestBody.get().contains("name=\"document_id\""));
        assertTrue(requestBody.get().contains("7"));
        assertTrue(requestBody.get().contains("filename=\"sample.pdf\""));
    }

    @Test
    void uploadDocumentSendsOnlyPresentMetadataParts() throws IOException {
        AtomicReference<String> requestBody = new AtomicReference<>();
        server.createContext("/documents", exchange -> {
            requestBody.set(readBody(exchange));
            sendJson(exchange, "{\"status\":\"success\",\"filename\":\"notice.hwp\",\"chunks\":2}");
        });
        MockMultipartFile file = new MockMultipartFile("file", "notice.hwp", "application/x-hwp", new byte[]{1, 2, 3});
        FastApiDocumentMetadata metadata = new FastApiDocumentMetadata(
                "www/bbs/11/1/a2", "https://www.example.ac.kr/notice/1", LocalDate.of(2026, 8, 1), 2026, 3L, "학사", false);

        fastApiClient.uploadDocument(file, 9L, metadata);

        String body = requestBody.get();
        for (String expected : List.of(
                "name=\"ledger_id\"", "www/bbs/11/1/a2",
                "name=\"source_url\"", "https://www.example.ac.kr/notice/1",
                "name=\"posted_at\"", "2026-08-01",
                "name=\"academic_year\"", "name=\"category_id\"", "name=\"category\"")) {
            assertTrue(body.contains(expected), expected);
        }

        fastApiClient.uploadDocument(file, 10L, FastApiDocumentMetadata.EMPTY);
        assertFalse(requestBody.get().contains("name=\"ledger_id\""));
        assertFalse(requestBody.get().contains("name=\"category\""));
        assertFalse(requestBody.get().contains("name=\"search_excluded\""));

        fastApiClient.uploadDocument(file, 11L, new FastApiDocumentMetadata(null, null, null, null, null, null, true));
        assertTrue(requestBody.get().contains("name=\"search_excluded\""));
    }

    @Test
    void uploadDocumentTurnsReadableRejectionIntoUnreadableError() {
        String reason = "암호가 걸렸거나 배포용으로 저장된 HWP 문서는 읽을 수 없습니다.";
        server.createContext("/documents", exchange -> sendJson(exchange, 422, "{\"detail\":\"" + reason + "\"}"));
        MockMultipartFile file = new MockMultipartFile("file", "secret.hwp", "application/x-hwp", new byte[]{1});

        CustomException exception = assertThrows(CustomException.class, () -> fastApiClient.uploadDocument(file, 11L));

        assertEquals(ErrorCode.DOCUMENT_UNREADABLE, exception.getErrorCode());
        assertEquals(reason, exception.getMessage());
    }

    @Test
    void uploadDocumentTreatsValidationErrorListAsUploadFailure() {
        server.createContext("/documents", exchange ->
                sendJson(exchange, 422, "{\"detail\":[{\"loc\":[\"body\",\"file\"],\"msg\":\"Field required\"}]}"));
        MockMultipartFile file = new MockMultipartFile("file", "a.pdf", MediaType.APPLICATION_PDF_VALUE, new byte[]{1});

        CustomException exception = assertThrows(CustomException.class, () -> fastApiClient.uploadDocument(file, 12L));

        assertEquals(ErrorCode.FASTAPI_UPLOAD_FAILED, exception.getErrorCode());
    }

    @Test
    void querySendsJsonRequest() {
        AtomicReference<String> contentType = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();

        server.createContext("/query", exchange -> {
            contentType.set(exchange.getRequestHeaders().getFirst(HttpHeaders.CONTENT_TYPE));
            requestBody.set(readBody(exchange));
            sendJson(exchange, "{\"answer\":\"답변\",\"sources\":[{\"document_id\":7,\"source\":\"sample.pdf\"}],"
                    + "\"trace\":{\"prompt\":\"프롬프트\",\"seconds\":{\"total\":1.5}}}");
        });

        FastApiQueryResponse response = fastApiClient.query("질문", 5, "관리자 정책");

        assertEquals("답변", response.getAnswer());
        assertEquals(1, response.getSources().size());
        // 처리 기록(ADR-0052)을 요청하고 받은 기록을 그대로 읽는다
        assertTrue(requestBody.get().contains("\"include_trace\":true"));
        assertEquals("프롬프트", response.getTrace().get("prompt"));
        assertTrue(contentType.get().startsWith(MediaType.APPLICATION_JSON_VALUE));
        assertTrue(requestBody.get().contains("\"question\":\"질문\""));
        assertTrue(requestBody.get().contains("\"top_k\":5"));
        assertTrue(requestBody.get().contains("\"system_prompt\":\"관리자 정책\""));
    }

    @Test
    void uploadDocumentWrapsServerError() {
        server.createContext("/documents", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });

        MockMultipartFile file = new MockMultipartFile(
                "file",
                "sample.pdf",
                MediaType.APPLICATION_PDF_VALUE,
                "pdf-content".getBytes(StandardCharsets.UTF_8)
        );

        CustomException exception = assertThrows(CustomException.class,
                () -> fastApiClient.uploadDocument(file, 7L));

        assertEquals(ErrorCode.FASTAPI_UPLOAD_FAILED, exception.getErrorCode());
    }

    @Test
    void uploadDocumentWrapsTimeout() {
        FastApiClient shortTimeoutClient = new FastApiClient(webClient, webClient, Duration.ofMillis(50), Duration.ofMillis(50));
        server.createContext("/documents", exchange -> {
            sleep(300);
            sendJson(exchange, "{\"status\":\"success\",\"filename\":\"sample.pdf\",\"chunks\":3}");
        });

        MockMultipartFile file = new MockMultipartFile(
                "file",
                "sample.pdf",
                MediaType.APPLICATION_PDF_VALUE,
                "pdf-content".getBytes(StandardCharsets.UTF_8)
        );

        CustomException exception = assertThrows(CustomException.class,
                () -> shortTimeoutClient.uploadDocument(file, 7L));

        assertEquals(ErrorCode.FASTAPI_TIMEOUT, exception.getErrorCode());
    }

    @Test
    void queryWrapsServerError() {
        server.createContext("/query", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });

        CustomException exception = assertThrows(CustomException.class,
                () -> fastApiClient.query("질문", 5));

        assertEquals(ErrorCode.FASTAPI_QUERY_FAILED, exception.getErrorCode());
    }

    @Test
    void queryWrapsTimeout() {
        FastApiClient shortTimeoutClient = new FastApiClient(webClient, webClient, Duration.ofMillis(50), Duration.ofMillis(50));
        server.createContext("/query", exchange -> {
            sleep(300);
            sendJson(exchange, "{\"answer\":\"답변\",\"sources\":[]}");
        });

        CustomException exception = assertThrows(CustomException.class,
                () -> shortTimeoutClient.query("질문", 5));

        assertEquals(ErrorCode.FASTAPI_TIMEOUT, exception.getErrorCode());
    }

    @Test
    void streamQueryReadsSseDataEvents() {
        AtomicReference<String> contentType = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();

        server.createContext("/query/stream", exchange -> {
            contentType.set(exchange.getRequestHeaders().getFirst(HttpHeaders.CONTENT_TYPE));
            requestBody.set(readBody(exchange));
            byte[] response = """
                    data: {"token":"안녕"}

                    data: {"done":true,"sources":[]}

                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.TEXT_EVENT_STREAM_VALUE);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });

        List<String> events = fastApiClient.streamQuery("질문", 5, "관리자 정책")
                .collectList()
                .block(Duration.ofSeconds(3));

        assertEquals(List.of("{\"token\":\"안녕\"}", "{\"done\":true,\"sources\":[]}"), events);
        assertTrue(requestBody.get().contains("\"include_trace\":true"));
        assertTrue(contentType.get().startsWith(MediaType.APPLICATION_JSON_VALUE));
        assertTrue(requestBody.get().contains("\"question\":\"질문\""));
        assertTrue(requestBody.get().contains("\"top_k\":5"));
        assertTrue(requestBody.get().contains("\"system_prompt\":\"관리자 정책\""));
    }

    private String readBody(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    @Test
    void listDocumentChunksReadsResponseLargerThanDefaultBuffer() {
        // 이슈 #149: 큰 문서의 청크 목록은 WebClient 기본 버퍼(256KB)를 넘는다. 설정한 한도로 만든 클라이언트는 끝까지 읽는다
        String content = "가나대학 실습실 안전진단 결과 문장이다. ".repeat(40);
        StringBuilder body = new StringBuilder("{\"chunks\":[");
        for (int index = 0; index < 400; index++) {
            if (index > 0) {
                body.append(',');
            }
            body.append("{\"id\":\"461_").append(index).append("\",\"chunk_index\":").append(index)
                    .append(",\"content\":\"").append(content).append("\",\"metadata\":{\"document_id\":\"461\"}}");
        }
        body.append("]}");
        assertTrue(body.toString().getBytes(StandardCharsets.UTF_8).length > 256 * 1024);
        server.createContext("/documents/461/chunks", exchange -> sendJson(exchange, body.toString()));
        String baseUrl = "http://localhost:" + server.getAddress().getPort();
        FastApiWebClientConfig config = new FastApiWebClientConfig();

        WebClient configured = config.fastApiBlockingWebClient(
                baseUrl, Duration.ofSeconds(1), Duration.ofSeconds(5), DataSize.ofMegabytes(16));
        List<FastApiDocumentChunkResponse> chunks =
                new FastApiClient(configured, configured, Duration.ofSeconds(5), Duration.ofSeconds(5)).listDocumentChunks(461L);
        assertEquals(400, chunks.size());
        assertEquals(399, chunks.get(399).getChunkIndex());

        // 한도가 기본값(256KB)이면 같은 응답에서 실패한다(이슈 #149 재현)
        WebClient small = config.fastApiBlockingWebClient(
                baseUrl, Duration.ofSeconds(1), Duration.ofSeconds(5), DataSize.ofKilobytes(256));
        assertThrows(CustomException.class,
                () -> new FastApiClient(small, small, Duration.ofSeconds(5), Duration.ofSeconds(5)).listDocumentChunks(461L));
    }

    @Test
    void getDocumentTableReadsTableAndIgnoresUnknownFields() throws IOException {
        server.createContext("/documents/51/tables/1", exchange -> sendJson(exchange, """
                {"document_id": 51, "table_number": 1, "reason": null, "새 칸": 1, "table": {
                 "title": "Ⅰ. 등록금 > 1. 계열별 등록금", "source": "2027학년도 가나대학 등록금 안내.pdf", "academic_year": 2027,
                 "posted_at": "2027-01-15", "page_start": 2, "page_end": null, "shape": "raw",
                 "header": ["|계열|등록금|", "|---|---|"], "lines": ["|계열|등록금|", "|---|---|", "|공학|380만원|"],
                 "notes": ["※ 입학금 별도"]}}"""));
        server.createContext("/documents/51/tables/2", exchange -> sendJson(exchange,
                "{\"document_id\": 51, \"table_number\": 2, \"table\": null, \"reason\": \"table_not_found\"}"));

        FastApiDocumentTableResponse found = fastApiClient.getDocumentTable(51L, 1);
        FastApiDocumentTableResponse missing = fastApiClient.getDocumentTable(51L, 2);

        assertEquals(new FastApiDocumentTableResponse(51L, 1, new FastApiDocumentTableResponse.Table(
                "Ⅰ. 등록금 > 1. 계열별 등록금", 2027, "raw", List.of("|계열|등록금|", "|---|---|"),
                List.of("|계열|등록금|", "|---|---|", "|공학|380만원|"), List.of("※ 입학금 별도")), null), found);
        assertEquals("table_not_found", missing.reason());
        assertTrue(missing.table() == null);
    }

    @Test
    void getDocumentTablesReadsListAndReason() {
        server.createContext("/documents/51/tables", exchange -> sendJson(exchange, """
                {"document_id": 51, "reason": null, "tables": [
                 {"table_number": 1, "title": "계열별 등록금", "header": ["|계열|등록금|", "|---|---|"], "page_start": 2, "row_count": 3}]}"""));
        server.createContext("/documents/52/tables", exchange -> sendJson(exchange,
                "{\"document_id\": 52, \"tables\": [], \"reason\": \"load_failed\"}"));

        assertEquals(new FastApiDocumentTablesResponse(51L, List.of(new FastApiDocumentTablesResponse.Summary(
                1, "계열별 등록금", List.of("|계열|등록금|", "|---|---|"))), null), fastApiClient.getDocumentTables(51L));
        assertEquals("load_failed", fastApiClient.getDocumentTables(52L).reason());
    }

    @Test
    void getDocumentTableMapsFailuresAndUsesTableTimeout() {
        server.createContext("/documents/51/tables/1", exchange -> sendJson(exchange, 500, "{}"));
        server.createContext("/documents/51/tables/2", exchange -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            sendJson(exchange, "{}");
        });
        FastApiClient shortTable = new FastApiClient(webClient, webClient, Duration.ofSeconds(3), Duration.ofMillis(50));

        assertEquals(ErrorCode.FASTAPI_QUERY_FAILED,
                assertThrows(CustomException.class, () -> fastApiClient.getDocumentTable(51L, 1)).getErrorCode());
        assertEquals(ErrorCode.FASTAPI_TIMEOUT,
                assertThrows(CustomException.class, () -> shortTable.getDocumentTable(51L, 2)).getErrorCode());
    }

    private void sendJson(HttpExchange exchange, String body) throws IOException {
        sendJson(exchange, 200, body);
    }

    private void sendJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] response = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        exchange.sendResponseHeaders(status, response.length);
        exchange.getResponseBody().write(response);
        exchange.close();
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}

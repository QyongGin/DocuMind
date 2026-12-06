package com.documind.documind.global.infra.fastapi;

import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 관리자 문서 검토용 AI 서버 호출 테스트. 응답 예시는 AI 서버 계약과 같은 모양의 가나대학 지어낸 데이터다.
 */
class FastApiAdminReviewClientTest {

    private HttpServer server;
    private WebClient webClient;
    private FastApiClient fastApiClient;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.start();
        webClient = WebClient.builder().baseUrl("http://localhost:" + server.getAddress().getPort()).build();
        fastApiClient = new FastApiClient(webClient, webClient, Duration.ofSeconds(3), Duration.ofSeconds(3),
                Duration.ofSeconds(3));
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    @DisplayName("업로드: 묶음 값과 주석 대장은 값이 있을 때만 Form에 싣는다")
    void uploadSendsGroupKeyAndNotesLedgerOnlyWhenPresent() {
        AtomicReference<String> body = new AtomicReference<>();
        server.createContext("/documents", exchange -> {
            body.set(readBody(exchange));
            sendJson(exchange, 200, "{\"status\":\"success\",\"filename\":\"a.pdf\",\"chunks\":2}");
        });
        MockMultipartFile file = new MockMultipartFile("file", "a.pdf", MediaType.APPLICATION_PDF_VALUE, new byte[]{1});
        String ledger = "{\"reviewed\":{\"after\":true,\"before\":false},\"tables\":{\"1\":{\"after\":[\"※ 회원은 3월 기준\"]}}}";

        fastApiClient.uploadDocument(file, 21L, new FastApiDocumentMetadata(
                null, null, null, 2026, null, null, false, "가나대학 장학금 안내", ledger));

        assertTrue(body.get().contains("name=\"group_key\""));
        assertTrue(body.get().contains("가나대학 장학금 안내"));
        assertTrue(body.get().contains("name=\"notes_ledger\""));
        assertTrue(body.get().contains("※ 회원은 3월 기준"));

        fastApiClient.uploadDocument(file, 22L, new FastApiDocumentMetadata(
                null, null, null, 2026, null, null, false, " ", null));

        assertFalse(body.get().contains("name=\"group_key\""));
        assertFalse(body.get().contains("name=\"notes_ledger\""));
    }

    @Test
    @DisplayName("업로드: 지금 쓰는 메타데이터(칸 일곱)는 요청 파트가 전과 같다")
    void existingUploadRequestIsUnchanged() {
        AtomicReference<String> body = new AtomicReference<>();
        server.createContext("/documents", exchange -> {
            body.set(readBody(exchange));
            sendJson(exchange, 200, "{\"status\":\"success\",\"filename\":\"a.hwp\",\"chunks\":2}");
        });
        MockMultipartFile file = new MockMultipartFile("file", "a.hwp", "application/x-hwp", new byte[]{1});

        fastApiClient.uploadDocument(file, 23L, new FastApiDocumentMetadata(
                "www/bbs/11/1/a2", "https://www.example.ac.kr/notice/1", LocalDate.of(2026, 2, 3), 2026, 3L, "학사",
                true));

        assertEquals(List.of("file", "document_id", "ledger_id", "source_url", "posted_at", "academic_year",
                "category_id", "category", "search_excluded"), partNames(body.get()));
    }

    @Test
    @DisplayName("업로드 응답의 대장 못 넣은 줄 수를 읽는다. 없으면 null")
    void uploadReadsNotesLedgerMissing() {
        server.createContext("/documents", exchange -> sendJson(exchange, 200,
                "{\"status\":\"success\",\"filename\":\"a.pdf\",\"chunks\":4,\"notes_ledger_missing\":1}"));
        MockMultipartFile file = new MockMultipartFile("file", "a.pdf", MediaType.APPLICATION_PDF_VALUE, new byte[]{1});

        FastApiUploadResponse response = fastApiClient.uploadDocument(file, 24L);

        assertEquals(4, response.getChunks());
        assertEquals(1, response.getNotesLedgerMissing());
        assertNull(new FastApiUploadResponse("success", "a.pdf", 4).getNotesLedgerMissing());
    }

    @Test
    @DisplayName("묶음 후보: 목록의 빈 칸은 빼고 보내고 응답을 읽는다")
    void findGroupCandidates() {
        AtomicReference<String> request = new AtomicReference<>();
        server.createContext("/review/group-candidates", exchange -> {
            request.set(readBody(exchange));
            sendJson(exchange, 200, GROUP_CANDIDATES_RESPONSE);
        });
        List<FastApiGroupCandidatesRequest.CatalogEntry> catalog = List.of(
                new FastApiGroupCandidatesRequest.CatalogEntry(2L, "2026학년도 가나대학 등록금 납부 안내.hwp", null,
                        "학사공지", "2026-02-03", 2026, null, "https://www.example.ac.kr/notice/2"),
                new FastApiGroupCandidatesRequest.CatalogEntry(1L, "2025학년도 가나대학 등록금 납부 안내.hwp", null,
                        "학사공지", "2025-02-03", 2025, "가나-등록금", null));

        FastApiGroupCandidatesResponse response = fastApiClient.findGroupCandidates(2L, catalog);

        assertTrue(request.get().startsWith("{\"document_id\":2,\"catalog\":[{\"document_id\":2,"), request.get());
        assertTrue(request.get().contains("\"post_key\":\"https://www.example.ac.kr/notice/2\""));
        assertTrue(request.get().contains("\"posted_at\":\"2026-02-03\""));
        assertFalse(request.get().contains("parent_title"));
        assertFalse(request.get().contains("null"));
        assertEquals(1, request.get().split("post_key", -1).length - 1);

        assertEquals("2", response.documentId());
        assertEquals("RULE", response.method());
        assertEquals(new FastApiGroupCandidatesResponse.YearChoice(2026, "제목 학년도"), response.year());
        assertEquals(new FastApiGroupCandidatesResponse.YearCandidate(2026, "게시일", "2026-02-03"),
                response.years().get(1));
        FastApiGroupCandidatesResponse.Member member = response.members().getFirst();
        assertEquals("1", member.documentId());
        assertEquals(2025, member.academicYear());
        assertEquals("가나-등록금", member.groupKey());
        assertEquals(new FastApiGroupCandidatesResponse.Signals(true, true, false, true), member.signals());
        assertTrue(member.edition());
        assertFalse(member.renamed());
        assertEquals("가나대학등록금납부안내", member.evidence().get("title"));
        assertEquals(3, ((Map<?, ?>) member.evidence().get("header")).get("matched_tables"));
        assertEquals(new FastApiGroupCandidatesResponse.Weak("5", "weak", 0.2, "1"), response.weak().getFirst());
    }

    @Test
    @DisplayName("묶음 후보: 대상 없음(404)과 원문을 못 읽음(503)을 오류 코드로 바꾼다")
    void findGroupCandidatesFailures() {
        server.createContext("/review/group-candidates", exchange -> sendJson(exchange, 503,
                "{\"detail\":\"색인의 원문 블록을 읽지 못했습니다.\"}"));
        List<FastApiGroupCandidatesRequest.CatalogEntry> catalog = List.of(
                new FastApiGroupCandidatesRequest.CatalogEntry(2L, null, null, null, null, null, null, null));

        assertEquals(ErrorCode.FASTAPI_UNAVAILABLE, assertThrows(CustomException.class,
                () -> fastApiClient.findGroupCandidates(2L, catalog)).getErrorCode());

        server.removeContext("/review/group-candidates");
        server.createContext("/review/group-candidates", exchange -> sendJson(exchange, 404, "{\"detail\":\"없음\"}"));
        assertEquals(ErrorCode.FASTAPI_QUERY_FAILED, assertThrows(CustomException.class,
                () -> fastApiClient.findGroupCandidates(2L, catalog)).getErrorCode());
    }

    @Test
    @DisplayName("묶음 후보는 표 조회보다 긴 대기를 쓴다")
    void findGroupCandidatesUsesReviewTimeout() {
        server.createContext("/review/group-candidates", exchange -> {
            sleep(300);
            sendJson(exchange, 200, GROUP_CANDIDATES_RESPONSE);
        });
        FastApiClient shortTableLongReview = new FastApiClient(webClient, webClient, Duration.ofSeconds(3),
                Duration.ofMillis(50), Duration.ofSeconds(3));
        FastApiClient shortReview = new FastApiClient(webClient, webClient, Duration.ofSeconds(3),
                Duration.ofSeconds(3), Duration.ofMillis(50));
        List<FastApiGroupCandidatesRequest.CatalogEntry> catalog = List.of(
                new FastApiGroupCandidatesRequest.CatalogEntry(2L, null, null, null, null, null, null, null));

        assertEquals("RULE", shortTableLongReview.findGroupCandidates(2L, catalog).method());
        assertEquals(ErrorCode.FASTAPI_TIMEOUT, assertThrows(CustomException.class,
                () -> shortReview.findGroupCandidates(2L, catalog)).getErrorCode());
    }

    @Test
    @DisplayName("표 앞뒤 줄: 표마다 한 항목인 목록을 읽는다")
    void getTableContext() {
        server.createContext("/documents/881/table-context", exchange -> sendJson(exchange, 200, TABLE_CONTEXT_RESPONSE));

        List<FastApiTableContext> tables = fastApiClient.getTableContext(881L);

        assertEquals(1, tables.size());
        FastApiTableContext table = tables.getFirst();
        assertEquals(1, table.tableNumber());
        assertEquals("동아리 현황", table.title());
        assertEquals(4, table.rowsTotal());
        assertEquals(List.of("|분과|동아리|회원|", "|---|---|---|"), table.header());
        assertEquals("|체육|바람길|20명|", table.headRows().get(2));
        assertEquals(new FastApiTableContext.Line(4, "## 동아리 현황", "##동아리현황", false, null),
                table.linesBefore().get(1));
        assertEquals(new FastApiTableContext.Line(1, "※ 회원은 3월 기준", "※회원은3월기준", true, "symbol_rule"),
                table.linesAfter().getFirst());
        assertEquals(Map.of(), table.repeats().before());
        assertEquals(Map.of("2", 1), table.repeats().after());
    }

    @Test
    @DisplayName("표 앞뒤 줄: 표 없는 문서의 빈 목록은 정상이고 503은 오류다")
    void getTableContextEmptyAndUnavailable() {
        server.createContext("/documents/882/table-context", exchange -> sendJson(exchange, 200, "[]"));
        server.createContext("/documents/883/table-context", exchange -> sendJson(exchange, 503,
                "{\"detail\":\"표 조각을 읽지 못했습니다.\"}"));

        assertEquals(List.of(), fastApiClient.getTableContext(882L));
        assertEquals(ErrorCode.FASTAPI_UNAVAILABLE, assertThrows(CustomException.class,
                () -> fastApiClient.getTableContext(883L)).getErrorCode());
    }

    @Test
    @DisplayName("메타데이터 고치기: PATCH 본문에 보낸 칸만, null 칸은 null로 싣는다")
    void patchMetadata() {
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<String> contentType = new AtomicReference<>();
        AtomicReference<String> request = new AtomicReference<>();
        server.createContext("/documents/24/metadata", exchange -> {
            method.set(exchange.getRequestMethod());
            contentType.set(exchange.getRequestHeaders().getFirst(HttpHeaders.CONTENT_TYPE));
            request.set(readBody(exchange));
            sendJson(exchange, 200, """
                    {"document_id": "24", "updated_entries": 5,
                     "collections": {"documents": 3, "source_blocks": 1, "retrieval_chunks": 1}, "fields": ["group_key"]}""");
        });

        FastApiMetadataPatchResponse response = fastApiClient.patchMetadata(24L, MetadataPatch.empty().withGroupKey(null));

        assertEquals("PATCH", method.get());
        assertTrue(contentType.get().startsWith(MediaType.APPLICATION_JSON_VALUE));
        assertEquals("{\"group_key\":null}", request.get());
        assertEquals(new FastApiMetadataPatchResponse("24", 5,
                Map.of("documents", 3, "source_blocks", 1, "retrieval_chunks", 1), List.of("group_key")), response);
    }

    @Test
    @DisplayName("메타데이터 고치기: 고칠 칸이 없으면 부르지 않고, AI 거절은 오류 코드로 바꾼다")
    void patchMetadataGuardsAndFailures() {
        server.createContext("/documents/25/metadata", exchange -> sendJson(exchange, 422, "{\"detail\":\"고칠 칸이 없습니다.\"}"));

        assertThrows(IllegalArgumentException.class, () -> fastApiClient.patchMetadata(25L, MetadataPatch.empty()));
        assertEquals(ErrorCode.FASTAPI_QUERY_FAILED, assertThrows(CustomException.class,
                () -> fastApiClient.patchMetadata(25L, MetadataPatch.empty().withAcademicYear(2025))).getErrorCode());
    }

    @Test
    @DisplayName("표 소개 글 다시 만들기: 문서 번호 목록을 보내고 결과를 읽는다")
    void rebuildTableCards() {
        AtomicReference<String> request = new AtomicReference<>();
        server.createContext("/table-cards/rebuild", exchange -> {
            request.set(readBody(exchange));
            sendJson(exchange, 200, """
                    {"status": "partial", "documents": 2, "documents_with_cards": 1, "cards": 3, "removed_cards": 3,
                     "row_names": false, "failed": [{"document_id": "31", "error": "RuntimeError: 임베딩 실패"}],
                     "elapsed": 0.42}""");
        });

        FastApiTableCardRebuildResponse response = fastApiClient.rebuildTableCards(List.of(30L, 31L));

        assertEquals("{\"document_ids\":[30,31]}", request.get());
        assertEquals("partial", response.status());
        assertEquals(2, response.documents());
        assertEquals(3, response.cards());
        assertTrue(response.hasFailures());
        assertEquals(new FastApiTableCardRebuildResponse.Failure("31", "RuntimeError: 임베딩 실패"),
                response.failed().getFirst());
    }

    @Test
    @DisplayName("표 소개 글 다시 만들기: 빈 목록은 부르지 않는다(빈 본문은 AI 서버에서 전체 문서다)")
    void rebuildTableCardsRejectsEmptyList() {
        assertThrows(IllegalArgumentException.class, () -> fastApiClient.rebuildTableCards(List.of()));
    }

    private static final String GROUP_CANDIDATES_RESPONSE = """
            {"document_id": "2", "method": "RULE", "year": {"year": 2026, "source": "제목 학년도"},
             "years": [{"year": 2026, "source": "제목 학년도", "evidence": "2026학년도 가나대학 등록금 납부 안내.hwp"},
                       {"year": 2026, "source": "게시일", "evidence": "2026-02-03"}],
             "members": [{"document_id": "1", "title": "2025학년도 가나대학 등록금 납부 안내.hwp", "academic_year": 2025,
                          "group_key": "가나-등록금",
                          "signals": {"title": true, "header": true, "body": false, "board_format": true},
                          "edition": true, "renamed": false,
                          "evidence": {"title": "가나대학등록금납부안내",
                                       "header": {"matched_tables": 3, "tables_a": 3, "tables_b": 3, "best": 1.0,
                                                  "line": "|구분|납부 기간|납부 방법|"}}}],
             "weak": [{"document_id": "5", "reason": "weak", "best_title_similarity": 0.2, "closest": "1"}],
             "extra": "새 칸"}""";

    private static final String TABLE_CONTEXT_RESPONSE = """
            [{"table_number": 1, "title": "동아리 현황",
              "head_rows": ["|분과|동아리|회원|", "|---|---|---|", "|체육|바람길|20명|", "|음악|소리샘|30명|"],
              "rows_total": 4,
              "lines_before": [{"n": 3, "text": "아래 표를 참고하세요.", "key": "아래표를참고하세요.", "candidate": false, "source": null},
                               {"n": 4, "text": "## 동아리 현황", "key": "##동아리현황", "candidate": false, "source": null}],
              "lines_after": [{"n": 1, "text": "※ 회원은 3월 기준", "key": "※회원은3월기준", "candidate": true, "source": "symbol_rule"},
                              {"n": 2, "text": "※ 문의: 학생지원팀", "key": "※문의:학생지원팀", "candidate": true, "source": "symbol_rule"}],
              "repeats": {"before": {}, "after": {"2": 1}},
              "header": ["|분과|동아리|회원|", "|---|---|---|"]}]""";

    // multipart 본문에서 파트 이름을 나온 순서대로 읽는다
    private static List<String> partNames(String body) {
        return java.util.regex.Pattern.compile("name=\"([a-z_]+)\"").matcher(body).results()
                .map(match -> match.group(1)).toList();
    }

    private static String readBody(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static void sendJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] response = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        exchange.sendResponseHeaders(status, response.length);
        exchange.getResponseBody().write(response);
        exchange.close();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}

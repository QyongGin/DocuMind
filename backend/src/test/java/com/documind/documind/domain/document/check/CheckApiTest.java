package com.documind.documind.domain.document.check;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentEdition;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentSource;
import com.documind.documind.domain.document.change.DocumentChange;
import com.documind.documind.domain.document.change.DocumentChangeItem;
import com.documind.documind.domain.document.change.DocumentChangeItemRepository;
import com.documind.documind.domain.document.change.DocumentChangeRepository;
import com.documind.documind.domain.document.change.LedgerSnapshot;
import com.documind.documind.domain.document.notes.NotesLedger;
import com.documind.documind.domain.document.notes.NotesLedgerRepository;
import com.documind.documind.domain.document.notes.TableNote;
import com.documind.documind.domain.document.review.DocumentReview;
import com.documind.documind.domain.document.review.DocumentReviewRepository;
import com.documind.documind.domain.document.review.ReviewCandidates;
import com.documind.documind.global.auth.JwtProvider;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse.Summary;
import com.documind.documind.global.infra.fastapi.FastApiGroupCandidatesResponse;
import com.documind.documind.global.infra.fastapi.FastApiIndexSummaryResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 검사 여덟(#366, 명세 8절): 항목마다 세는 법 한 경우 이상, 전체 범위의 약한 구성원 SKIPPED. 데이터는 지어낸 학교(가나대학)다.
 * 문서마다 표 둘(학사일정, 수강 신청)이 있다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CheckApiTest {

    private static final String CALENDAR = "가나대학 학사일정";
    private static final List<Summary> TABLES = List.of(
            new Summary(1, "학사일정", List.of("|월|일정|비고|", "|---|---|---|")),
            new Summary(2, "수강 신청", List.of("|구분|기간|", "|---|---|")));
    private static final ObjectMapper JSON = new ObjectMapper();

    @MockitoBean
    private FastApiClient fastApiClient;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtProvider jwtProvider;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DocumentChangeRepository changeRepository;

    @Autowired
    private DocumentChangeItemRepository itemRepository;

    @Autowired
    private DocumentReviewRepository reviewRepository;

    @Autowired
    private NotesLedgerRepository ledgerRepository;

    @Autowired
    private CheckRunRepository runRepository;

    private User admin;

    @BeforeEach
    void setUp() {
        admin = userRepository.save(User.create("admin", "encoded-password", User.Role.ADMIN));
        when(fastApiClient.getDocumentTables(anyLong())).thenAnswer(invocation ->
                new FastApiDocumentTablesResponse(invocation.getArgument(0), TABLES, null));
    }

    @AfterEach
    void tearDown() {
        for (int i = 0; i < 100 && !runRepository.findAllByStatus(CheckRun.Status.RUNNING).isEmpty(); i++) {
            sleep();
        }
        runRepository.deleteAll();
        itemRepository.deleteAll();
        changeRepository.deleteAll();
        reviewRepository.deleteAll();
        ledgerRepository.deleteAll();
        documentRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    @DisplayName("묶음 범위 여덟 항목: 항목마다 센 수와 줄")
    void groupScope_allItems() throws Exception {
        Document a2026 = save(CALENDAR, 2026, null);
        Document b2026 = save(CALENDAR, 2026, "가나대학해시1234567890abcdef");
        Document y2025 = save(CALENDAR, 2025, "가나대학다른해시abcdef");
        Document noYear = save(CALENDAR, null, null);
        Document copy = save(CALENDAR, 2026, "가나대학해시1234567890abcdef");
        copy.failProcessing(0, "가나대학 시험 실패");
        documentRepository.save(copy);
        a2026.recordNotesLedgerMissing(2);
        documentRepository.save(a2026);
        // 학년도 빈 문서의 열린 검토에 학년도 후보 2026
        DocumentReview review = DocumentReview.open(noYear.getId(), DocumentReview.Method.RULE);
        review.completeCandidates(new ReviewCandidates(List.of(), null,
                List.of(new ReviewCandidates.YearCandidate(2026, "TITLE", "2026학년도")), null, Map.of()).toJson());
        reviewRepository.save(review);
        // a2026의 가장 최근 대장 반영: 표 1에 주석 한 줄을 더함
        DocumentChange change = DocumentChange.start(DocumentChange.Kind.REVIEW, DocumentChange.Method.REINDEX, "{}",
                admin.getId());
        change.markApplied();
        changeRepository.save(change);
        String ledger = LedgerSnapshot.of(NotesLedger.Origin.REVIEW, true, false, List.of(new LedgerSnapshot.Line(1,
                TableNote.Side.AFTER, 1, "※ 가나대학 주석", TableNote.Source.ADMIN))).toItemJson();
        itemRepository.save(DocumentChangeItem.of(change.getId(), a2026.getId(), DocumentChangeItem.Field.NOTES_LEDGER,
                null, ledger, DocumentChangeItem.IndexStatus.DONE));
        ledgerRepository.save(NotesLedger.of(a2026.getId(), true, false, NotesLedger.Origin.REVIEW, change.getId()));
        // 대표: 처리 끝난 문서 가운데 학년도가 가장 크고 번호가 가장 큰 문서(실패한 copy가 아니라 b2026)
        when(fastApiClient.findGroupCandidates(eq(b2026.getId()), any())).thenReturn(new FastApiGroupCandidatesResponse(
                String.valueOf(b2026.getId()), "RULE", null, List.of(), List.of(),
                List.of(new FastApiGroupCandidatesResponse.Weak(String.valueOf(y2025.getId()), "weak", 0.2,
                        String.valueOf(a2026.getId())))));
        // 색인: a2026은 대장 표시, y2025는 옛 묶음 값, 학년도 빈 문서는 색인에 없음
        when(fastApiClient.getIndexSummary(anyLong())).thenAnswer(invocation -> {
            Long id = invocation.getArgument(0);
            Document document = documentRepository.findById(id).orElseThrow();
            if (id.equals(noYear.getId())) {
                return missing(id);
            }
            return summary(document, id.equals(y2025.getId()) ? "가나대학 학사 일정" : document.getGroupKey(),
                    id.equals(a2026.getId()));
        });

        JsonNode result = run(Map.of("scope", "GROUP", "groupKey", CALENDAR));

        assertEquals("GROUP", result.get("scope").asText());
        assertEquals(CALENDAR, result.get("target").asText());
        JsonNode same = item(result, "SAME_YEAR_MULTI");
        assertEquals("WARN", same.get("level").asText());
        assertEquals(2026, same.get("rows").get(0).get("academicYear").asInt());
        assertEquals(List.of(a2026.getId(), b2026.getId(), copy.getId()),
                longs(same.get("rows").get(0).get("documentIds")));
        // 2025 문서의 표 둘이 2026 문서 셋(실패한 사본도 해 탭에 듦) 때문에 탭을 잃는다
        assertEquals(2, same.get("rows").get(0).get("tablesLosingTab").asInt());

        JsonNode yearMissing = item(result, "YEAR_MISSING");
        assertEquals(1, yearMissing.get("count").asInt());
        assertEquals(noYear.getId(), yearMissing.get("rows").get(0).get("documentId").asLong());
        assertEquals(2026, yearMissing.get("rows").get(0).get("yearCandidates").get(0).asInt());

        JsonNode tabs = item(result, "TAB_TABLES");
        // 2026 셋은 2025와 탭이 뜨고, 2025는 같은 해 여럿, 학년도 빈 문서는 NO_YEAR
        assertEquals(6, tabs.get("summary").get("withTabs").asInt());
        assertEquals(4, tabs.get("count").asInt());
        assertEquals(List.of("MULTI_MATCH_IN_YEAR", "MULTI_MATCH_IN_YEAR", "NO_YEAR", "NO_YEAR"),
                texts(tabs.get("rows"), "reason"));

        JsonNode missing = item(result, "NOTES_MISSING");
        assertEquals(1, missing.get("count").asInt());
        assertEquals(2, missing.get("rows").get(0).get("missing").asInt());

        JsonNode notes = item(result, "NOTES_CHANGED");
        assertEquals(1, notes.get("count").asInt());
        assertEquals(1, notes.get("rows").get(0).get("tableNumber").asInt());
        assertEquals(1, notes.get("rows").get(0).get("added").asInt());
        assertEquals(change.getId(), notes.get("rows").get(0).get("changeId").asLong());

        JsonNode weak = item(result, "WEAK_MEMBERS");
        assertEquals(y2025.getId(), weak.get("rows").get(0).get("documentId").asLong());
        assertEquals(a2026.getId(), weak.get("rows").get(0).get("closestDocumentId").asLong());

        JsonNode index = item(result, "INDEX_MISMATCH");
        assertEquals(2, index.get("count").asInt());
        assertEquals(List.of("GROUP_KEY", "INDEX_MISSING"), texts(index.get("rows"), "field"));

        JsonNode duplicate = item(result, "DUPLICATE_CONTENT");
        assertEquals(1, duplicate.get("count").asInt());
        assertEquals(List.of(b2026.getId(), copy.getId()), longs(duplicate.get("rows").get(0).get("documentIds")));
        assertEquals(12, duplicate.get("rows").get(0).get("contentSha256").asText().length());
    }

    @Test
    @DisplayName("색인에만 대장 표시가 있으면 고침은 NOTES_IMPORT다. 바뀐 주석은 대장 넣기와 색인 맞추기 반영을 세지 않고, 앞뒤가 같은 "
            + "대장 항목은 마지막 대장 변경을 가리지 않는다")
    void notesImportAndSyncItems() throws Exception {
        Document stored = save(CALENDAR, 2026, null);
        Document indexOnly = save(CALENDAR, 2025, null);
        String ledger = LedgerSnapshot.of(NotesLedger.Origin.REVIEW, true, false, List.of(new LedgerSnapshot.Line(1,
                TableNote.Side.AFTER, 1, "※ 가나대학 주석", TableNote.Source.ADMIN))).toItemJson();
        DocumentChange review = DocumentChange.start(DocumentChange.Kind.REVIEW, DocumentChange.Method.REINDEX, "{}",
                admin.getId());
        review.markApplied();
        changeRepository.save(review);
        itemRepository.save(DocumentChangeItem.of(review.getId(), stored.getId(), DocumentChangeItem.Field.NOTES_LEDGER,
                null, ledger, DocumentChangeItem.IndexStatus.DONE));
        DocumentChange sync = DocumentChange.start(DocumentChange.Kind.INDEX_SYNC, DocumentChange.Method.REINDEX, "{}",
                admin.getId());
        sync.markApplied();
        changeRepository.save(sync);
        itemRepository.save(DocumentChangeItem.of(sync.getId(), stored.getId(), DocumentChangeItem.Field.NOTES_LEDGER,
                ledger, ledger, DocumentChangeItem.IndexStatus.DONE));
        ledgerRepository.save(NotesLedger.of(stored.getId(), true, false, NotesLedger.Origin.REVIEW, review.getId()));
        // 대장 넣기와 색인 맞추기는 대장이 없던 문서에 줄이 생겨도 관리자가 주석을 바꾼 것이 아니다
        Document imported = save(CALENDAR, 2024, null);
        Document synced = save(CALENDAR, 2023, null);
        for (DocumentChange.Kind kind : List.of(DocumentChange.Kind.IMPORT, DocumentChange.Kind.INDEX_SYNC)) {
            DocumentChange other = DocumentChange.start(kind, DocumentChange.Method.DB_ONLY, "{}", admin.getId());
            other.markApplied();
            changeRepository.save(other);
            Document target = kind == DocumentChange.Kind.IMPORT ? imported : synced;
            itemRepository.save(DocumentChangeItem.of(other.getId(), target.getId(),
                    DocumentChangeItem.Field.NOTES_LEDGER, null, ledger, DocumentChangeItem.IndexStatus.DONE));
            ledgerRepository.save(NotesLedger.of(target.getId(), true, false, NotesLedger.Origin.IMPORTED, null));
        }
        when(fastApiClient.getIndexSummary(anyLong())).thenAnswer(invocation -> {
            Document document = documentRepository.findById(invocation.getArgument(0)).orElseThrow();
            return summary(document, document.getGroupKey(), true);
        });

        JsonNode result = run(Map.of("scope", "GROUP", "groupKey", CALENDAR,
                "items", List.of("NOTES_CHANGED", "INDEX_MISMATCH")));

        JsonNode notes = item(result, "NOTES_CHANGED");
        assertEquals(1, notes.get("count").asInt());
        assertEquals(review.getId(), notes.get("rows").get(0).get("changeId").asLong());
        JsonNode index = item(result, "INDEX_MISMATCH");
        assertEquals(1, index.get("count").asInt());
        JsonNode row = index.get("rows").get(0);
        assertEquals(indexOnly.getId(), row.get("documentId").asLong());
        assertEquals("NOTES_REVIEWED", row.get("field").asText());
        assertEquals("NOTES_IMPORT", row.get("fix").asText());
    }

    @Test
    @DisplayName("색인 어긋남은 네 컬렉션 합이 0일 때만 색인에 없음이고, 검색 제외 문서의 묶음 값 빠짐은 잡는다. 요약을 못 읽으면 "
            + "고침 없이 따로 둔다. 해 탭은 검색 문서의 표만 센다")
    void indexSummaryAndSearchableTabs() throws Exception {
        save(CALENDAR, 2026, null);
        excluded(save(CALENDAR, 2025, null));
        Document oldBroken = excluded(save(CALENDAR, 2024, null));
        Document gone = save(CALENDAR, 2023, null);
        Document unread = save(CALENDAR, 2022, null);
        Document flipped = save(CALENDAR, 2021, null);
        when(fastApiClient.getIndexSummary(anyLong())).thenAnswer(invocation -> {
            Long id = invocation.getArgument(0);
            Document document = documentRepository.findById(id).orElseThrow();
            if (id.equals(gone.getId())) {
                return missing(id);
            }
            if (id.equals(unread.getId())) {
                throw new CustomException(ErrorCode.FASTAPI_TIMEOUT);
            }
            if (id.equals(flipped.getId())) {
                // 검색에 다시 넣었는데 색인은 아직 검색 제외로 남은 문서
                return new FastApiIndexSummaryResponse(id, Map.of("source_blocks", 4), List.of(CALENDAR),
                        List.of(2021), true, false);
            }
            if (id.equals(oldBroken.getId())) {
                // 검색 제외 지난 판: 원문 조각에 묶음 값이 없고(세지 않음) 학년도도 하나가 비었다(센다)
                return new FastApiIndexSummaryResponse(id, Map.of("source_blocks", 4), Arrays.asList(CALENDAR, null),
                        Arrays.asList(2024, null), true, false);
            }
            return summary(document, CALENDAR, false);
        });

        JsonNode result = run(Map.of("scope", "GROUP", "groupKey", CALENDAR,
                "items", List.of("TAB_TABLES", "INDEX_MISMATCH")));

        // 검색 문서 넷(2026, 2023, 2022, 2021)의 표 여덟만 센다. 지난 판 둘은 판으로만 쓰인다
        JsonNode tabs = item(result, "TAB_TABLES");
        assertEquals(8, tabs.get("summary").get("withTabs").asInt());
        assertEquals(0, tabs.get("summary").get("withoutTabs").asInt());
        JsonNode index = item(result, "INDEX_MISMATCH");
        assertEquals(4, index.get("count").asInt());
        assertEquals(List.of(String.valueOf(oldBroken.getId()), String.valueOf(gone.getId()),
                String.valueOf(unread.getId()), String.valueOf(flipped.getId())), texts(index.get("rows"), "documentId"));
        assertEquals(List.of("ACADEMIC_YEAR", "INDEX_MISSING", "INDEX_UNREADABLE", "SEARCH_EXCLUDED"),
                texts(index.get("rows"), "field"));
        assertEquals(CheckService.EXCLUDED_GROUP_NOT_COMPARED, index.get("reason").asText());
        assertTrue(index.get("rows").get(0).get("index").get(1).isNull());
        assertTrue(texts(index.get("rows"), "field").stream().noneMatch("GROUP_KEY"::equals));
        assertEquals("INDEX_SYNC", index.get("rows").get(1).get("fix").asText());
        assertTrue(index.get("rows").get(2).get("fix").isNull());

        // 지난 판이 검색 제외뿐인 묶음: 그 판으로 지금 문서의 탭이 뜬다
        save("가나대학 장학금 안내", 2026, null);
        excluded(save("가나대학 장학금 안내", 2025, null));
        JsonNode scholarship = item(run(Map.of("scope", "GROUP", "groupKey", "가나대학 장학금 안내",
                "items", List.of("TAB_TABLES"))), "TAB_TABLES");
        assertEquals(2, scholarship.get("summary").get("withTabs").asInt());
        assertEquals(0, scholarship.get("summary").get("withoutTabs").asInt());
    }

    @Test
    @DisplayName("대표 문서가 있는 해는 같은 해 여럿이 OK다. 고른 항목만 센다")
    void primaryYearIsOk() throws Exception {
        Document a2026 = save(CALENDAR, 2026, null);
        save(CALENDAR, 2026, null);
        a2026.choosePrimary();
        documentRepository.save(a2026);

        JsonNode result = run(Map.of("scope", "GROUP", "groupKey", CALENDAR, "items", List.of("SAME_YEAR_MULTI")));

        assertEquals(1, result.get("items").size());
        assertEquals("OK", item(result, "SAME_YEAR_MULTI").get("level").asText());
        verify(fastApiClient, never()).getIndexSummary(anyLong());
    }

    @Test
    @DisplayName("전체 범위의 약한 구성원은 SKIPPED, 묶음 없는 문서 범위도 SKIPPED. 묶음 문서는 묶음 단위로 센다")
    void skipped() throws Exception {
        Document alone = save(null, 2026, null);
        Document grouped = save(CALENDAR, 2026, null);
        save(CALENDAR, 2025, null);

        JsonNode all = run(Map.of("scope", "ALL", "items", List.of("WEAK_MEMBERS", "TAB_TABLES")));
        assertEquals("SKIPPED", item(all, "WEAK_MEMBERS").get("level").asText());
        assertTrue(item(all, "WEAK_MEMBERS").get("reason").asText().startsWith("전체 범위"));
        assertEquals(4, item(all, "TAB_TABLES").get("summary").get("withTabs").asInt());
        assertEquals(List.of("NO_GROUP", "NO_GROUP"), texts(item(all, "TAB_TABLES").get("rows"), "reason"));
        verify(fastApiClient, never()).findGroupCandidates(anyLong(), any());

        JsonNode single = run(Map.of("scope", "DOCUMENT", "documentId", alone.getId(),
                "items", List.of("WEAK_MEMBERS")));
        assertEquals("SKIPPED", item(single, "WEAK_MEMBERS").get("level").asText());
        assertFalse(item(single, "WEAK_MEMBERS").get("reason").asText().startsWith("전체 범위"));

        JsonNode member = run(Map.of("scope", "DOCUMENT", "documentId", grouped.getId(),
                "items", List.of("TAB_TABLES")));
        assertEquals(4, item(member, "TAB_TABLES").get("summary").get("withTabs").asInt());
    }

    @Test
    @DisplayName("잘못된 요청 400, 없는 문서와 묶음과 검사는 404")
    void errors() throws Exception {
        mockMvc.perform(post("/api/admin/checks").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"scope\":\"DOCUMENT\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/admin/checks").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scope\":\"GROUP\",\"groupKey\":\"가나대학 없는 묶음\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/admin/checks").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"scope\":\"DOCUMENT\",\"documentId\":987654}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/admin/checks/987654").header("Authorization", bearer()))
                .andExpect(status().isNotFound());
    }

    // ---- 도우미

    private JsonNode run(Map<String, Object> body) throws Exception {
        String started = mockMvc.perform(post("/api/admin/checks").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body)))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        long checkId = JSON.readTree(started).get("data").get("checkId").asLong();
        for (int i = 0; i < 100; i++) {
            String response = mockMvc.perform(get("/api/admin/checks/" + checkId).header("Authorization", bearer()))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            JsonNode data = JSON.readTree(response).get("data");
            if (!"RUNNING".equals(data.get("status").asText())) {
                assertEquals("DONE", data.get("status").asText());
                return data;
            }
            sleep();
        }
        return fail("검사가 끝나지 않았습니다. checkId=" + checkId);
    }

    private static JsonNode item(JsonNode result, String name) {
        for (JsonNode item : result.get("items")) {
            if (name.equals(item.get("item").asText())) {
                return item;
            }
        }
        return fail("항목이 없습니다: " + name);
    }

    private static List<Long> longs(JsonNode array) {
        return java.util.stream.StreamSupport.stream(array.spliterator(), false).map(JsonNode::asLong).toList();
    }

    private static List<String> texts(JsonNode rows, String field) {
        return java.util.stream.StreamSupport.stream(rows.spliterator(), false)
                .map(row -> row.get(field).asText()).toList();
    }

    // 색인 요약 하나. 검색 제외 문서는 source_blocks에만 있다
    private static FastApiIndexSummaryResponse summary(Document document, String groupKey, boolean notesReviewed) {
        return summary(document, Collections.singletonList(groupKey), notesReviewed);
    }

    private static FastApiIndexSummaryResponse summary(Document document, List<String> groupKeys,
                                                       boolean notesReviewed) {
        boolean excluded = document.isSearchExcluded();
        Map<String, Integer> collections = excluded
                ? Map.of("documents", 0, "retrieval_chunks", 0, "source_blocks", 4, "table_cards", 0)
                : Map.of("documents", 5, "retrieval_chunks", 3, "source_blocks", 3, "table_cards", 1);
        return new FastApiIndexSummaryResponse(document.getId(), collections, groupKeys,
                Collections.singletonList(document.getAcademicYear()), excluded, notesReviewed);
    }

    private static FastApiIndexSummaryResponse missing(Long documentId) {
        return new FastApiIndexSummaryResponse(documentId, Map.of("documents", 0, "retrieval_chunks", 0,
                "source_blocks", 0, "table_cards", 0), List.of(), List.of(), false, false);
    }

    private Document excluded(Document document) {
        document.applyEdition(new DocumentEdition(document.getGroupKey(), true));
        return documentRepository.save(document);
    }

    private Document save(String groupKey, Integer academicYear, String sha) {
        Document doc = Document.create(admin, null, "f.pdf", "가나대학 문서", 10L, "application/pdf",
                new DocumentSource(null, null, null, academicYear), sha);
        doc.applyEdition(new DocumentEdition(groupKey, false));
        doc.completeProcessing(3, 10L);
        return documentRepository.save(doc);
    }

    private static void sleep() {
        try {
            Thread.sleep(50);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String bearer() {
        return "Bearer " + jwtProvider.generateToken(admin.getUsername(), User.Role.ADMIN.name(), admin.getId());
    }
}

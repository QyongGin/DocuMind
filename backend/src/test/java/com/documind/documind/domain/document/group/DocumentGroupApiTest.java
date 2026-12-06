package com.documind.documind.domain.document.group;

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
import com.documind.documind.domain.document.review.DocumentReview;
import com.documind.documind.domain.document.review.DocumentReviewRepository;
import com.documind.documind.domain.document.review.ReviewDraft;
import com.documind.documind.global.auth.JwtProvider;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse.Summary;
import com.documind.documind.global.infra.fastapi.FastApiMetadataPatchResponse;
import com.documind.documind.global.infra.fastapi.FastApiTableCardRebuildResponse;
import com.documind.documind.global.infra.fastapi.MetadataPatch;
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
import org.springframework.test.web.servlet.ResultActions;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 묶음 목록과 묶음 하나, 묶음 작업 다섯의 미리 보기와 반영, 검토 미리 보기(#366). 데이터는 지어낸 학교(가나대학)다.
 * 문서마다 표 둘(학사일정, 수강 신청)이 있고, 같은 묶음의 다른 해 문서에서 같은 머리글끼리 짝이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DocumentGroupApiTest {

    private static final String CALENDAR = "가나대학 학사일정";
    private static final String CALENDAR_TYPO = "가나대학 학사 일정";
    private static final String SCHOLARSHIP = "가나대학 장학금 안내";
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

    private User admin;

    @BeforeEach
    void setUp() {
        admin = userRepository.save(User.create("admin", "encoded-password", User.Role.ADMIN));
        when(fastApiClient.getDocumentTables(anyLong())).thenAnswer(invocation ->
                new FastApiDocumentTablesResponse(invocation.getArgument(0), TABLES, null));
        when(fastApiClient.patchMetadata(anyLong(), any(MetadataPatch.class)))
                .thenReturn(new FastApiMetadataPatchResponse("1", 3, Map.of(), List.of()));
        when(fastApiClient.rebuildTableCards(any()))
                .thenReturn(new FastApiTableCardRebuildResponse("success", 1, 1, 1, 1, List.of()));
    }

    @AfterEach
    void tearDown() {
        for (int i = 0; i < 100 && !changeRepository.findAllByStatus(DocumentChange.Status.APPLYING).isEmpty(); i++) {
            sleep();
        }
        itemRepository.deleteAll();
        changeRepository.deleteAll();
        reviewRepository.deleteAll();
        documentRepository.deleteAll();
        userRepository.deleteAll();
    }

    // ---- 10. 목록, 11. 묶음 하나

    @Test
    @DisplayName("묶음 목록: 이름 부분 일치, 문서 수 많은 순, 같은 해 여럿과 대표, 학년도 빈 수, 들어올 검토 대기 수")
    void list() throws Exception {
        Document a2026 = save(CALENDAR, 2026);
        Document b2026 = save(CALENDAR, 2026);
        save(CALENDAR, 2025);
        save(CALENDAR, null);
        primary(b2026);
        save(SCHOLARSHIP, 2025);
        save(SCHOLARSHIP, 2024);
        Document pending = save(null, 2026);
        pending.markPendingReview();
        documentRepository.save(pending);
        DocumentReview review = DocumentReview.open(pending.getId(), DocumentReview.Method.RULE);
        review.saveDraft(new ReviewDraft(SCHOLARSHIP, List.of(), 2026, false, true, null).toJson(), 0);
        reviewRepository.save(review);

        perform(get("/api/admin/document-groups").param("q", "가나대학"))
                .andExpect(jsonPath("$.data.total", is(2)))
                .andExpect(jsonPath("$.data.groups[0].groupKey", is(CALENDAR)))
                .andExpect(jsonPath("$.data.groups[0].documentCount", is(4)))
                .andExpect(jsonPath("$.data.groups[0].years", contains(2025, 2026)))
                .andExpect(jsonPath("$.data.groups[0].multiDocYears[0].academicYear", is(2026)))
                .andExpect(jsonPath("$.data.groups[0].multiDocYears[0].documentCount", is(2)))
                .andExpect(jsonPath("$.data.groups[0].multiDocYears[0].primaryDocumentId", is(b2026.getId().intValue())))
                .andExpect(jsonPath("$.data.groups[0].missingYearCount", is(1)))
                .andExpect(jsonPath("$.data.groups[1].groupKey", is(SCHOLARSHIP)))
                .andExpect(jsonPath("$.data.groups[1].pendingCount", is(1)));
        perform(get("/api/admin/document-groups").param("q", "장학"))
                .andExpect(jsonPath("$.data.total", is(1)));
        assertFalse(a2026.isYearPrimary());
    }

    @Test
    @DisplayName("묶음 하나: 문서마다 최근 반영 상태, 해마다 대표와 같은 해 여럿, 해 탭 수와 까닭. 없는 묶음은 404")
    void detail() throws Exception {
        Document a2026 = save(CALENDAR, 2026);
        Document b2026 = save(CALENDAR, 2026);
        Document y2025 = save(CALENDAR, 2025);
        DocumentChange change = DocumentChange.start(DocumentChange.Kind.MOVE, DocumentChange.Method.METADATA, "{}",
                admin.getId());
        change.markMismatch("가나대학 시험");
        changeRepository.save(change);
        itemRepository.save(DocumentChangeItem.of(change.getId(), y2025.getId(), DocumentChangeItem.Field.GROUP_KEY,
                CALENDAR_TYPO, CALENDAR, DocumentChangeItem.IndexStatus.FAILED));

        perform(get("/api/admin/document-groups/detail").param("groupKey", CALENDAR))
                .andExpect(jsonPath("$.data.groupKey", is(CALENDAR)))
                .andExpect(jsonPath("$.data.documents", hasSize(3)))
                .andExpect(jsonPath("$.data.documents[0].documentId", is(a2026.getId().intValue())))
                .andExpect(jsonPath("$.data.documents[0].tableCount", is(2)))
                .andExpect(jsonPath("$.data.documents[0].lastChangeStatus", nullValue()))
                .andExpect(jsonPath("$.data.documents[2].lastChangeStatus", is("MISMATCH")))
                .andExpect(jsonPath("$.data.documents[2].postedAt", is(y2025.getCreatedAt().toLocalDate().toString())))
                .andExpect(jsonPath("$.data.years[0].academicYear", is(2026)))
                .andExpect(jsonPath("$.data.years[0].documentIds",
                        contains(a2026.getId().intValue(), b2026.getId().intValue())))
                .andExpect(jsonPath("$.data.years[0].multi", is(true)))
                .andExpect(jsonPath("$.data.years[0].primaryDocumentId", nullValue()))
                // 2026 두 문서는 2025 하나와 짝이라 탭이 뜨고, 2025 문서는 2026이 둘이라 뜨지 않는다
                .andExpect(jsonPath("$.data.tabs.tablesWithTabs", is(4)))
                .andExpect(jsonPath("$.data.tabs.tablesWithoutTabs", is(2)))
                .andExpect(jsonPath("$.data.tabs.reasons.MULTI_MATCH_IN_YEAR", is(2)));

        perform(get("/api/admin/document-groups/detail").param("groupKey", "가나대학 없는 묶음"), 404)
                .andExpect(jsonPath("$.code", is("GROUP_NOT_FOUND")));
    }

    // ---- 12. 미리 보기

    @Test
    @DisplayName("미리 보기: 같은 해 문서 둘 → 대표를 고르면 탭이 생긴다(가나대학 문서 셋, 표 둘). DB는 그대로")
    void preview_primaryGainsTabs() throws Exception {
        Document a2026 = save(CALENDAR, 2026);
        save(CALENDAR, 2026);
        save(CALENDAR, 2025);

        perform(post("/api/admin/document-groups/changes/preview"), Map.of("type", "PRIMARY", "groupKey", CALENDAR,
                "academicYear", 2026, "documentId", a2026.getId()))
                .andExpect(jsonPath("$.data.tablesBefore", is(4)))
                .andExpect(jsonPath("$.data.tablesAfter", is(6)))
                .andExpect(jsonPath("$.data.gained", hasSize(2)))
                .andExpect(jsonPath("$.data.warnings", hasSize(0)));
        assertFalse(reload(a2026).isYearPrimary());

        perform(post("/api/admin/document-groups/changes/preview"), Map.of("type", "YEAR",
                "documentId", a2026.getId(), "academicYear", 2024))
                .andExpect(jsonPath("$.data.tablesAfter", is(6)));
    }

    @Test
    @DisplayName("미리 보기: 옮겨서 같은 해 문서가 둘이 되면 탭을 잃고 MULTI_MATCH_IN_YEAR 경고")
    void preview_moveMakesMulti() throws Exception {
        save(CALENDAR, 2026);
        save(CALENDAR, 2025);
        Document typo = save(CALENDAR_TYPO, 2025);

        perform(post("/api/admin/document-groups/changes/preview"), body("type", "MOVE",
                "documentIds", List.of(typo.getId()), "toGroupKey", CALENDAR))
                .andExpect(jsonPath("$.data.tablesBefore", is(4)))
                .andExpect(jsonPath("$.data.lost", hasSize(2)))
                .andExpect(jsonPath("$.data.lost[0].reason", is("MULTI_MATCH_IN_YEAR")))
                .andExpect(jsonPath("$.data.warnings[0].code", is("MULTI_MATCH_IN_YEAR")))
                .andExpect(jsonPath("$.data.warnings[0].academicYear", is(2025)));
    }

    // ---- 13. 반영

    @Test
    @DisplayName("옮기기: 묶음 값을 바꾸고 대표가 풀리며 둘 다 항목으로 남는다. PATCH, 미리 보기 기록. null이면 묶음에서 뺀다")
    void move() throws Exception {
        Document doc = save(CALENDAR_TYPO, 2024);
        primary(doc);
        Document other = save(CALENDAR, 2025);

        Long changeId = apply(body("type", "MOVE", "documentIds", List.of(doc.getId()), "toGroupKey", CALENDAR));

        DocumentChange change = await(changeId);
        assertEquals(DocumentChange.Kind.MOVE, change.getKind());
        assertEquals(DocumentChange.Method.METADATA, change.getMethod());
        assertTrue(change.getPreviewJson().contains("\"tablesAfter\":4"));
        assertEquals(CALENDAR, reload(doc).getGroupKey());
        assertFalse(reload(doc).isYearPrimary());
        assertEquals(Map.of(DocumentChangeItem.Field.GROUP_KEY, CALENDAR, DocumentChangeItem.Field.YEAR_PRIMARY,
                "false"), afterValues(changeId, doc.getId()));
        verify(fastApiClient).patchMetadata(eq(doc.getId()),
                argThat(patch -> patch.toJson().equals("{\"group_key\":\"" + CALENDAR + "\"}")));

        await(apply(body("type", "MOVE", "documentIds", List.of(other.getId()), "toGroupKey", null)));
        assertNull(reload(other).getGroupKey());
    }

    @Test
    @DisplayName("합치기: 여러 묶음의 문서가 한 묶음으로. 묶음 하나에 새 이름이면 이름 고치기")
    void merge() throws Exception {
        Document a = save(CALENDAR_TYPO, 2024);
        Document b = save(CALENDAR, 2025);

        Long changeId = apply(body("type", "MERGE", "fromGroupKeys", List.of(CALENDAR_TYPO, CALENDAR),
                "toGroupKey", CALENDAR));

        assertEquals(DocumentChange.Status.APPLIED, await(changeId).getStatus());
        assertEquals(CALENDAR, reload(a).getGroupKey());
        assertEquals(List.of(a.getId()), itemRepository.findAllByChangeIdOrderByIdAsc(changeId).stream()
                .map(DocumentChangeItem::getDocumentId).distinct().toList());

        await(apply(body("type", "MERGE", "fromGroupKeys", List.of(CALENDAR), "toGroupKey", "가나대학 학사 안내")));
        assertEquals("가나대학 학사 안내", reload(a).getGroupKey());
        assertEquals("가나대학 학사 안내", reload(b).getGroupKey());
    }

    @Test
    @DisplayName("나누기: 일부를 새 묶음으로. 새 이름이 이미 있으면 400, 그 묶음에 없는 문서면 400")
    void split() throws Exception {
        Document a = save(CALENDAR, 2026);
        Document b = save(CALENDAR, 2025);
        save(SCHOLARSHIP, 2025);

        perform(post("/api/admin/document-groups/changes"), body("type", "SPLIT", "groupKey", CALENDAR,
                "documentIds", List.of(a.getId()), "newGroupKey", SCHOLARSHIP), 400)
                .andExpect(jsonPath("$.code", is("GROUP_CHANGE_INVALID")))
                .andExpect(jsonPath("$.detail.field", is("newGroupKey")));
        perform(post("/api/admin/document-groups/changes"), body("type", "SPLIT", "groupKey", SCHOLARSHIP,
                "documentIds", List.of(a.getId()), "newGroupKey", "가나대학 학사일정 공지"), 400)
                .andExpect(jsonPath("$.detail.field", is("documentIds")));

        await(apply(body("type", "SPLIT", "groupKey", CALENDAR, "documentIds", List.of(a.getId()),
                "newGroupKey", "가나대학 학사일정 공지")));
        assertEquals("가나대학 학사일정 공지", reload(a).getGroupKey());
        assertEquals(CALENDAR, reload(b).getGroupKey());
    }

    @Test
    @DisplayName("대표 고르기: 같은 해의 다른 대표는 같은 반영에서 꺼지고 DB만이라 바로 끝난다. null이면 대표를 푼다")
    void primary() throws Exception {
        Document a = save(CALENDAR, 2026);
        Document b = save(CALENDAR, 2026);
        primary(a);

        Long changeId = apply(body("type", "PRIMARY", "groupKey", CALENDAR, "academicYear", 2026,
                "documentId", b.getId()));

        DocumentChange change = changeRepository.findById(changeId).orElseThrow();
        assertEquals(DocumentChange.Status.APPLIED, change.getStatus());
        assertEquals(DocumentChange.Method.DB_ONLY, change.getMethod());
        assertFalse(reload(a).isYearPrimary());
        assertTrue(reload(b).isYearPrimary());
        verify(fastApiClient, never()).patchMetadata(anyLong(), any(MetadataPatch.class));

        perform(post("/api/admin/document-groups/changes"), body("type", "PRIMARY", "groupKey", CALENDAR,
                "academicYear", 2025, "documentId", b.getId()), 400)
                .andExpect(jsonPath("$.detail.field", is("documentId")));

        apply(body("type", "PRIMARY", "groupKey", CALENDAR, "academicYear", 2026, "documentId", null));
        assertFalse(reload(b).isYearPrimary());
    }

    @Test
    @DisplayName("학년도 고치기: 학년도를 바꾸고 null이면 비운다. 범위 밖은 400")
    void year() throws Exception {
        Document doc = save(CALENDAR, 2026);

        Long changeId = apply(body("type", "YEAR", "documentId", doc.getId(), "academicYear", 2025));

        await(changeId);
        assertEquals(2025, reload(doc).getAcademicYear());
        assertEquals(Map.of(DocumentChangeItem.Field.ACADEMIC_YEAR, "2025"), afterValues(changeId, doc.getId()));
        await(apply(body("type", "YEAR", "documentId", doc.getId(), "academicYear", null)));
        assertNull(reload(doc).getAcademicYear());
        perform(post("/api/admin/document-groups/changes"), body("type", "YEAR", "documentId", doc.getId(),
                "academicYear", 1800), 400)
                .andExpect(jsonPath("$.detail.field", is("academicYear")));
    }

    @Test
    @DisplayName("검토 대기와 승인 안 함 문서, 없는 문서, 빈 묶음 이름은 400 GROUP_CHANGE_INVALID")
    void invalid() throws Exception {
        Document pending = save(null, 2026);
        pending.markPendingReview();
        documentRepository.save(pending);

        perform(post("/api/admin/document-groups/changes"), body("type", "MOVE",
                "documentIds", List.of(pending.getId()), "toGroupKey", CALENDAR), 400)
                .andExpect(jsonPath("$.code", is("GROUP_CHANGE_INVALID")))
                .andExpect(jsonPath("$.detail.documentId", is(pending.getId().intValue())));
        perform(post("/api/admin/document-groups/changes/preview"), body("type", "YEAR",
                "documentId", 987654, "academicYear", 2025), 400)
                .andExpect(jsonPath("$.detail.field", is("documentId")));
        perform(post("/api/admin/document-groups/changes"), body("type", "MERGE",
                "fromGroupKeys", List.of(CALENDAR), "toGroupKey", "  "), 400)
                .andExpect(jsonPath("$.detail.field", is("toGroupKey")));
        perform(post("/api/admin/document-groups/changes"), body("type", "COPY"), 400);
        assertTrue(changeRepository.findAll().isEmpty());
    }

    // ---- 7. 검토 미리 보기, 15. 되돌릴 수 없는 까닭

    @Test
    @DisplayName("검토 미리 보기: 초안을 반영하면 생기는 탭을 센다. 결정 전에도 되고, 반영하면 미리 보기가 기록에 남는다")
    void reviewPreview() throws Exception {
        save(CALENDAR, 2025);
        Document pending = save(null, 2026);
        pending.markPendingReview();
        documentRepository.save(pending);
        DocumentReview review = DocumentReview.open(pending.getId(), DocumentReview.Method.RULE);
        review.saveDraft(new ReviewDraft(CALENDAR, List.of(), 2026, false, true, null).toJson(), 0);
        reviewRepository.save(review);

        perform(post("/api/admin/documents/" + pending.getId() + "/review/preview"))
                .andExpect(jsonPath("$.data.tablesBefore", is(0)))
                .andExpect(jsonPath("$.data.tablesAfter", is(4)))
                .andExpect(jsonPath("$.data.groups[0].documentsAfter", is(2)));
        perform(post("/api/admin/documents/987654/review/preview"), 404);
    }

    @Test
    @DisplayName("반영 기록에 되돌릴 수 없는 까닭 코드: 되돌릴 수 있으면 null, 더 최근 반영이 있으면 NOT_LATEST")
    void revertBlockedReason() throws Exception {
        Document doc = save(CALENDAR, 2026);
        Long first = await(apply(body("type", "YEAR", "documentId", doc.getId(), "academicYear", 2025))).getId();
        Long second = await(apply(body("type", "YEAR", "documentId", doc.getId(), "academicYear", 2024))).getId();
        DocumentChange imported = DocumentChange.start(DocumentChange.Kind.IMPORT, DocumentChange.Method.DB_ONLY, "{}",
                admin.getId());
        imported.markApplied();
        changeRepository.save(imported);

        perform(get("/api/admin/changes/" + second)).andExpect(jsonPath("$.data.revertBlockedReason", nullValue()));
        perform(get("/api/admin/changes/" + first)).andExpect(jsonPath("$.data.revertBlockedReason", is("NOT_LATEST")));
        perform(get("/api/admin/changes/" + imported.getId()))
                .andExpect(jsonPath("$.data.revertBlockedReason", is("KIND_NOT_REVERTIBLE")));
        perform(get("/api/admin/changes").param("documentId", String.valueOf(doc.getId())))
                .andExpect(jsonPath("$.data.changes[1].revertBlockedReason", is("NOT_LATEST")));
    }

    // ---- 도우미

    private Long apply(Map<String, Object> body) throws Exception {
        String response = perform(post("/api/admin/document-groups/changes"), body, 202)
                .andReturn().getResponse().getContentAsString();
        return JSON.readTree(response).get("data").get("changeId").asLong();
    }

    private ResultActions perform(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request)
            throws Exception {
        return perform(request, 200);
    }

    private ResultActions perform(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                                  int expected) throws Exception {
        return mockMvc.perform(request.header("Authorization", bearer())).andExpect(status().is(expected));
    }

    private ResultActions perform(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                                  Map<String, Object> body) throws Exception {
        return perform(request, body, 200);
    }

    private ResultActions perform(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                                  Map<String, Object> body, int expected) throws Exception {
        return perform(request.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body)),
                expected);
    }

    // null 값을 넣을 수 있는 본문(Map.of는 null을 받지 않는다)
    private static Map<String, Object> body(Object... pairs) {
        Map<String, Object> body = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            body.put((String) pairs[i], pairs[i + 1]);
        }
        return body;
    }

    private Map<DocumentChangeItem.Field, String> afterValues(Long changeId, Long documentId) {
        return itemRepository.findAllByChangeIdOrderByIdAsc(changeId).stream()
                .filter(item -> item.getDocumentId().equals(documentId))
                .collect(Collectors.toMap(DocumentChangeItem::getField, DocumentChangeItem::getAfterValue));
    }

    private Document save(String groupKey, Integer academicYear) {
        Document doc = Document.create(admin, null, "f.pdf", "가나대학 문서", 10L, "application/pdf",
                new DocumentSource(null, null, null, academicYear), null);
        doc.applyEdition(new DocumentEdition(groupKey, false));
        doc.completeProcessing(3, 10L);
        return documentRepository.save(doc);
    }

    private void primary(Document doc) {
        doc.choosePrimary();
        documentRepository.save(doc);
    }

    private Document reload(Document doc) {
        return documentRepository.findById(doc.getId()).orElseThrow();
    }

    private DocumentChange await(Long changeId) {
        for (int i = 0; i < 100; i++) {
            DocumentChange change = changeRepository.findById(changeId).orElseThrow();
            if (change.getStatus() != DocumentChange.Status.APPLYING) {
                return change;
            }
            sleep();
        }
        return fail("반영이 끝나지 않았습니다. changeId=" + changeId);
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

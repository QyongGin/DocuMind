package com.documind.documind.domain.document.review;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentEdition;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.DocumentSource;
import com.documind.documind.domain.document.change.DocumentChange;
import com.documind.documind.domain.document.change.DocumentChangeItemRepository;
import com.documind.documind.domain.document.change.DocumentChangeRepository;
import com.documind.documind.domain.document.notes.NotesLedger;
import com.documind.documind.domain.document.notes.NotesLedgerRepository;
import com.documind.documind.domain.document.notes.TableNote;
import com.documind.documind.domain.document.notes.TableNoteRepository;
import com.documind.documind.global.auth.JwtProvider;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentMetadata;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse;
import com.documind.documind.global.infra.fastapi.FastApiIndexSummaryResponse;
import com.documind.documind.global.infra.fastapi.FastApiMetadataPatchResponse;
import com.documind.documind.global.infra.fastapi.FastApiUploadResponse;
import com.documind.documind.global.infra.fastapi.MetadataPatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 문서 검토 API(#358): 검토 조회, 초안 저장과 결정, 반영, 지난 판 대장 받기. AI 서버는 모의 클라이언트다.
 * 데이터는 지어낸 학교(가나대학)다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DocumentReviewApiTest {

    private static final String GROUP = ReviewCandidateServiceTest.GROUP;

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void storageDir(DynamicPropertyRegistry registry) {
        registry.add("document.storage.dir", () -> storage.toString());
    }

    @MockitoBean
    private FastApiClient fastApiClient;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtProvider jwtProvider;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private DocumentReviewRepository reviewRepository;

    @Autowired
    private NotesLedgerRepository ledgerRepository;

    @Autowired
    private TableNoteRepository noteRepository;

    @Autowired
    private DocumentChangeRepository changeRepository;

    @Autowired
    private DocumentChangeItemRepository itemRepository;

    private User admin;
    private Document target;
    private Document last;
    private DocumentReview review;

    @BeforeEach
    void setUp() {
        admin = userRepository.save(User.create("admin", "encoded-password", User.Role.ADMIN));
        last = save("2025 장학금", GROUP, 2025);
        ledgerRepository.save(NotesLedger.of(last.getId(), true, true, NotesLedger.Origin.IMPORTED, null));
        noteRepository.save(TableNote.of(last.getId(), 1, TableNote.Side.AFTER, 0, ReviewCandidateServiceTest.INHERITED_LINE,
                TableNote.Source.IMPORTED));
        noteRepository.save(TableNote.of(last.getId(), 1, TableNote.Side.AFTER, 1, "※ 지난해에만 있던 줄",
                TableNote.Source.IMPORTED));

        target = Document.create(admin, null, "f.pdf", "2026 장학금", 10L, "application/pdf",
                new DocumentSource(null, null, null, 2026), null);
        target.markPendingReview();
        target.completeProcessing(3, 10L);
        target = withOriginal(documentRepository.save(target));
        review = DocumentReview.open(target.getId(), DocumentReview.Method.RULE);
        review.completeCandidates(new ReviewCandidates(List.of(), new ReviewCandidates.YearChoice(2026, "제목 학년도"),
                List.of(), new ReviewCandidates.InheritedFrom(last.getId(), 2025),
                Map.of(1, new ReviewCandidates.InheritedTable(last.getId(), 1, List.of("※장학금은중복하여받을수없음"),
                        List.of()))).toJson());
        review = reviewRepository.save(review);

        when(fastApiClient.getTableContext(anyLong())).thenReturn(ReviewCandidateServiceTest.context());
        when(fastApiClient.getIndexSummary(anyLong())).thenAnswer(invocation -> new FastApiIndexSummaryResponse(
                invocation.getArgument(0), Map.of("documents", 3), List.of(), List.of(), false, false));
        when(fastApiClient.getDocumentTables(last.getId())).thenReturn(new FastApiDocumentTablesResponse(last.getId(),
                List.of(new FastApiDocumentTablesResponse.Summary(1, "장학금 종류",
                        List.of(ReviewCandidateServiceTest.HEADER, "|---|---|---|"))), null));
        when(fastApiClient.uploadDocument(any(Resource.class), anyString(), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenReturn(new FastApiUploadResponse("success", "f.pdf", 4, 0));
        when(fastApiClient.patchMetadata(anyLong(), any(MetadataPatch.class)))
                .thenReturn(new FastApiMetadataPatchResponse("1", 3, Map.of(), List.of()));
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        // 뒤에서 도는 반영이 끝난 뒤 지운다
        for (int i = 0; i < 100 && !changeRepository.findAllByStatus(DocumentChange.Status.APPLYING).isEmpty(); i++) {
            Thread.sleep(50);
        }
        itemRepository.deleteAll();
        reviewRepository.deleteAll();
        noteRepository.deleteAll();
        ledgerRepository.deleteAll();
        changeRepository.deleteAll();
        documentRepository.deleteAll();
        userRepository.deleteAll();
    }

    // ---- 검토 조회

    @Test
    @DisplayName("검토 조회: 줄마다 물려받은 후보, 기호 규칙 후보, 같은 줄 수, 지금 대장에 있는지와 초안 줄 번호를 준다")
    void find_returnsTablesWithCandidates() throws Exception {
        review.saveDraft("{\"groupKey\":\"" + GROUP + "\",\"notes\":{\"afterReviewed\":true,\"beforeReviewed\":true,"
                + "\"tables\":{\"1\":{\"after\":[{\"n\":7,\"text\":\"※ 성적은 직전 학기 기준임\"}]}}}}", 0);
        reviewRepository.save(review);

        mockMvc.perform(get(path(target) + "/review").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.document.reviewStatus", is("PENDING")))
                .andExpect(jsonPath("$.data.document.hasStoredFile", is(true)))
                .andExpect(jsonPath("$.data.current.groupKey", nullValue()))
                .andExpect(jsonPath("$.data.current.notesLedger", nullValue()))
                .andExpect(jsonPath("$.data.review.candidatesStatus", is("READY")))
                .andExpect(jsonPath("$.data.review.draftVersion", is(1)))
                .andExpect(jsonPath("$.data.review.candidates.notesInheritedFrom.documentId", is(last.getId().intValue())))
                .andExpect(jsonPath("$.data.review.draft.groupKey", is(GROUP)))
                .andExpect(jsonPath("$.data.review.draft.searchable", is(true)))
                .andExpect(jsonPath("$.data.review.draft.notes.tables['1'].after", contains(2)))
                .andExpect(jsonPath("$.data.tables[0].inheritedFrom.tableNumber", is(1)))
                .andExpect(jsonPath("$.data.tables[0].linesAfter[0].source", is("INHERITED")))
                .andExpect(jsonPath("$.data.tables[0].linesAfter[1].source", is("RULE")))
                .andExpect(jsonPath("$.data.tables[0].linesAfter[1].repeats", is(2)))
                .andExpect(jsonPath("$.data.tables[0].linesAfter[2].candidate", is(false)))
                .andExpect(jsonPath("$.data.tables[0].linesBefore[0].source", nullValue()))
                .andExpect(jsonPath("$.data.tables[1].linesAfter[0].source", is("RULE")))
                .andExpect(jsonPath("$.data.tablesError", nullValue()))
                .andExpect(jsonPath("$.data.editable.notes", is(true)));
    }

    @Test
    @DisplayName("검토 조회: 열린 검토가 없는 기존 문서는 review가 null이고, 원본이 없으면 주석을 고칠 수 없으며 지금 대장 줄에 표시한다")
    void find_existingDocumentWithoutReview() throws Exception {
        mockMvc.perform(get(path(last) + "/review").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.review", nullValue()))
                .andExpect(jsonPath("$.data.current.groupKey", is(GROUP)))
                .andExpect(jsonPath("$.data.current.notesLedger.reviewed.after", is(true)))
                .andExpect(jsonPath("$.data.tables[0].linesAfter[0].current", is(true)))
                .andExpect(jsonPath("$.data.tables[0].linesAfter[1].current", is(false)))
                .andExpect(jsonPath("$.data.editable.notes", is(false)))
                .andExpect(jsonPath("$.data.editable.reason", is("ORIGINAL_FILE_MISSING")));
    }

    @Test
    @DisplayName("검토 조회: 표를 읽지 못하면 표 없이 문구를 싣고 200이다")
    void find_tableContextFailure_returnsTablesError() throws Exception {
        when(fastApiClient.getTableContext(anyLong())).thenThrow(new CustomException(ErrorCode.FASTAPI_UNAVAILABLE));

        mockMvc.perform(get(path(target) + "/review").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tables.length()", is(0)))
                .andExpect(jsonPath("$.data.tablesError", is(DocumentReviewService.TABLES_ERROR)));
    }

    // ---- 초안 저장

    @Test
    @DisplayName("초안 저장: 줄 번호를 글자와 출처로 바꿔 저장하고 판 번호를 늘린다. 읽은 판 번호가 다르면 409다")
    void save_storesDraftAndRejectsStaleVersion() throws Exception {
        mockMvc.perform(put(path(target) + "/review").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(body(0, "DRAFT", "[1, 2, 3]")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.review.draftVersion", is(1)))
                .andExpect(jsonPath("$.data.review.decision", nullValue()))
                .andExpect(jsonPath("$.data.review.draft.notes.tables['1'].after", contains(1, 2, 3)));

        ReviewDraft draft = ReviewDraft.read(reload(review).getDraftJson());
        assertEquals(List.of(TableNote.Source.INHERITED, TableNote.Source.RULE, TableNote.Source.ADMIN),
                draft.notes().tables().get(1).after().stream().map(ReviewDraft.Line::source).toList());
        assertEquals("나. 교외 장학금", draft.notes().tables().get(1).after().get(2).text());

        mockMvc.perform(put(path(target) + "/review").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(body(0, "DRAFT", "[1]")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("REVIEW_DRAFT_STALE")));
    }

    @Test
    @DisplayName("초안 저장: 학년도 범위 밖, 없는 줄 번호, 묶음 없는 대표 문서는 400이고 detail.field에 칸 이름을 준다")
    void save_validates() throws Exception {
        mockMvc.perform(put(path(target) + "/review").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"draftVersion\":0,\"decision\":\"DRAFT\",\"academicYear\":1989}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("REVIEW_INVALID")))
                .andExpect(jsonPath("$.detail.field", is("academicYear")));
        mockMvc.perform(put(path(target) + "/review").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(body(0, "DRAFT", "[9]")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail.field", is("notes.tables")));
        mockMvc.perform(put(path(target) + "/review").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"draftVersion\":0,\"decision\":\"DRAFT\",\"yearPrimary\":true,\"academicYear\":2026}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail.field", is("yearPrimary")));
        assertEquals(0, reload(review).getDraftVersion());
    }

    @Test
    @DisplayName("승인 안 함: 검토를 닫고 문서를 승인 안 함으로 두며 반영하지 않는다")
    void save_reject_closesReview() throws Exception {
        mockMvc.perform(put(path(target) + "/review").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(body(0, "REJECT", "[]")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.review.state", is("CLOSED")))
                .andExpect(jsonPath("$.data.review.decision", is("REJECT")))
                .andExpect(jsonPath("$.data.document.reviewStatus", is("REJECTED")));

        assertEquals(0, changeRepository.count());
        verify(fastApiClient, never()).deleteDocument(anyLong());
    }

    // ---- 반영

    @Test
    @DisplayName("반영: 결정 없는 검토는 409이고 아무것도 바뀌지 않는다")
    void apply_withoutDecision_returns409() throws Exception {
        mockMvc.perform(post(path(target) + "/review/apply").header("Authorization", bearer()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("REVIEW_NOT_DECIDED")));

        mockMvc.perform(put(path(target) + "/review").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(body(0, "APPROVE", "[1]")))
                .andExpect(status().isOk());
        mockMvc.perform(put(path(target) + "/review").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(body(1, "DRAFT", "[1]")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.review.decision", nullValue()));
        mockMvc.perform(post(path(target) + "/review/apply").header("Authorization", bearer()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("REVIEW_NOT_DECIDED")));
        assertEquals(0, changeRepository.count());
    }

    @Test
    @DisplayName("반영: 승인한 초안을 다시 색인으로 넣고 같은 묶음 문서를 옮기며, 끝나면 승인됨과 검토 닫힘이다")
    void apply_approved_reindexesAndMovesMembers() throws Exception {
        Document member = save("2024 장학금", "가나대학 장학 안내", 2024);
        String draft = "{\"draftVersion\":0,\"decision\":\"APPROVE\",\"groupKey\":\"" + GROUP + "\",\"memberIds\":["
                + last.getId() + "," + member.getId() + "],\"academicYear\":2026,\"yearPrimary\":false,"
                + "\"searchable\":true,\"notes\":{\"afterReviewed\":true,\"beforeReviewed\":true,"
                + "\"tables\":{\"1\":{\"after\":[1],\"before\":[]},\"2\":{\"after\":[],\"before\":[]}}}}";
        mockMvc.perform(put(path(target) + "/review").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(draft))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.review.decision", is("APPROVE")));

        mockMvc.perform(post(path(target) + "/review/apply").header("Authorization", bearer()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.status", is("APPLYING")))
                .andExpect(jsonPath("$.data.method", is("MIXED")))
                .andExpect(jsonPath("$.data.documents[0].documentId", is(target.getId().intValue())))
                .andExpect(jsonPath("$.data.documents[0].method", is("REINDEX")))
                .andExpect(jsonPath("$.data.documents[1].documentId", is(member.getId().intValue())))
                .andExpect(jsonPath("$.data.documents[1].method", is("METADATA")));

        DocumentChange change = await();
        assertEquals(DocumentChange.Kind.REVIEW, change.getKind());
        assertEquals(DocumentChange.Status.APPLIED, change.getStatus());
        Document approved = documentRepository.findById(target.getId()).orElseThrow();
        assertEquals(DocumentReviewStatus.APPROVED, approved.getReviewStatus());
        assertEquals(GROUP, approved.getGroupKey());
        assertTrue(!approved.isSearchExcluded());
        assertEquals(GROUP, documentRepository.findById(member.getId()).orElseThrow().getGroupKey());
        assertEquals(DocumentReview.State.CLOSED, reload(review).getState());
        assertEquals(change.getId(), reload(review).getChangeId());
        List<TableNote> notes = noteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(target.getId());
        assertEquals(List.of("※ 장학금은  중복하여 받을 수 없음"), notes.stream().map(TableNote::getLineText).toList());
        assertEquals(TableNote.Source.INHERITED, notes.get(0).getSource());
        ArgumentCaptor<FastApiDocumentMetadata> metadata = ArgumentCaptor.forClass(FastApiDocumentMetadata.class);
        verify(fastApiClient).uploadDocument(any(Resource.class), anyString(), eq(target.getId()), metadata.capture());
        assertEquals("{\"reviewed\":{\"after\":true,\"before\":true},\"tables\":{\"1\":{\"after\":"
                + "[\"※ 장학금은  중복하여 받을 수 없음\"],\"before\":[]}}}", metadata.getValue().notesLedgerJson());
    }

    @Test
    @DisplayName("반영: DB에 대장이 없고 색인에만 대장 표시가 있는 문서의 주석 반영은 409 NOTES_LEDGER_NOT_IMPORTED이고, "
            + "주석 없이 묶음과 학년도만 정한 초안은 반영된다")
    void apply_indexOnlyLedger_returns409() throws Exception {
        Document existing = withOriginal(save("가나대학 학사일정", "가나대학 학사 안내", 2025));
        when(fastApiClient.getIndexSummary(existing.getId())).thenReturn(new FastApiIndexSummaryResponse(
                existing.getId(), Map.of("documents", 3), List.of("가나대학 학사 안내"), List.of(2025), false, true));
        String withNotes = "{\"draftVersion\":0,\"decision\":\"APPROVE\",\"groupKey\":\"가나대학 학사 안내\","
                + "\"academicYear\":2025,\"searchable\":true,\"notes\":{\"afterReviewed\":true,"
                + "\"beforeReviewed\":false,\"tables\":{\"1\":{\"after\":[1],\"before\":[]}}}}";
        mockMvc.perform(put(path(existing) + "/review").header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON).content(withNotes)).andExpect(status().isOk());

        mockMvc.perform(post(path(existing) + "/review/apply").header("Authorization", bearer()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("DOCUMENT_NOT_READY")))
                .andExpect(jsonPath("$.detail.reason", is("NOTES_LEDGER_NOT_IMPORTED")));
        verify(fastApiClient, never()).deleteDocument(existing.getId());
        assertEquals(0, changeRepository.count());

        String withoutNotes = "{\"draftVersion\":1,\"decision\":\"APPROVE\",\"groupKey\":\"가나대학 학사일정 안내\","
                + "\"academicYear\":2025,\"searchable\":true}";
        mockMvc.perform(put(path(existing) + "/review").header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON).content(withoutNotes)).andExpect(status().isOk());
        mockMvc.perform(post(path(existing) + "/review/apply").header("Authorization", bearer()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.method", is("METADATA")));
        assertEquals(DocumentChange.Status.APPLIED, await().getStatus());
    }

    @Test
    @DisplayName("저장: 원본이 없는 문서에서 주석이 지금 대장과 달라지는 초안은 409이고 DB와 초안도 그대로다. 글이 같은 주석과 "
            + "묶음만 바꾼 초안은 저장되고 다시 색인 없이 반영된다")
    void save_notesWithoutOriginal_returns409() throws Exception {
        Document noOriginal = save("2025 학사 안내", GROUP, 2025);
        ledgerRepository.save(NotesLedger.of(noOriginal.getId(), true, false, NotesLedger.Origin.IMPORTED, null));
        noteRepository.save(TableNote.of(noOriginal.getId(), 1, TableNote.Side.AFTER, 0,
                ReviewCandidateServiceTest.RULE_LINE, TableNote.Source.IMPORTED));
        String changed = "{\"draftVersion\":0,\"decision\":\"APPROVE\",\"groupKey\":\"" + GROUP + "\","
                + "\"academicYear\":2025,\"searchable\":true,\"notes\":{\"afterReviewed\":true,"
                + "\"beforeReviewed\":false,\"tables\":{\"1\":{\"after\":[1],\"before\":[]}}}}";
        mockMvc.perform(put(path(noOriginal) + "/review").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(changed))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is("ORIGINAL_FILE_MISSING")));
        assertEquals(List.of(ReviewCandidateServiceTest.RULE_LINE),
                noteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(noOriginal.getId()).stream()
                        .map(TableNote::getLineText).toList());
        assertTrue(reviewRepository.findByDocumentIdAndState(noOriginal.getId(), DocumentReview.State.OPEN)
                .map(review -> review.getDraftJson() == null).orElse(true));

        // 표 1 뒤 2번 줄이 지금 대장 줄과 글이 같다(출처만 IMPORTED와 RULE로 다름)
        String sameNotes = "{\"draftVersion\":0,\"decision\":\"APPROVE\",\"groupKey\":\"가나대학 장학 안내\","
                + "\"academicYear\":2025,\"searchable\":true,\"notes\":{\"afterReviewed\":true,"
                + "\"beforeReviewed\":false,\"tables\":{\"1\":{\"after\":[2],\"before\":[]}}}}";
        mockMvc.perform(put(path(noOriginal) + "/review").header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON).content(sameNotes)).andExpect(status().isOk());
        mockMvc.perform(post(path(noOriginal) + "/review/apply").header("Authorization", bearer()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.method", is("METADATA")));
        assertEquals(DocumentChange.Status.APPLIED, await().getStatus());
        verify(fastApiClient, never()).deleteDocument(noOriginal.getId());
        assertEquals("가나대학 장학 안내", documentRepository.findById(noOriginal.getId()).orElseThrow().getGroupKey());
    }

    // ---- 지난 판 대장 받기

    @Test
    @DisplayName("지난 판 대장 받기: 짝 표의 줄 번호와 못 맞춘 줄 수, 짝 없는 표를 주고, 대장 없는 문서는 400이다")
    void inherit_returnsMatchedLines() throws Exception {
        mockMvc.perform(get(path(target) + "/review/inherit").param("fromDocumentId", last.getId().toString())
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fromAcademicYear", is(2025)))
                .andExpect(jsonPath("$.data.tables[0].tableNumber", is(1)))
                .andExpect(jsonPath("$.data.tables[0].fromTableNumber", is(1)))
                .andExpect(jsonPath("$.data.tables[0].after", contains(1)))
                .andExpect(jsonPath("$.data.tables[0].unmatchedLines", is(1)))
                .andExpect(jsonPath("$.data.unmatchedTables", contains(2)));

        Document plain = save("2023 장학금", GROUP, 2023);
        mockMvc.perform(get(path(target) + "/review/inherit").param("fromDocumentId", plain.getId().toString())
                        .header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("REVIEW_INVALID")));
    }

    @Test
    @DisplayName("검토 API - USER 권한 요청은 403이다")
    void userRole_returns403() throws Exception {
        String user = "Bearer " + jwtProvider.generateToken("user", User.Role.USER.name(), 999L);
        mockMvc.perform(get(path(target) + "/review").header("Authorization", user))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(path(target) + "/review/apply").header("Authorization", user))
                .andExpect(status().isForbidden());
    }

    // ---- 도우미

    private static String path(Document document) {
        return "/api/admin/documents/" + document.getId();
    }

    private static String body(int version, String decision, String table1After) {
        return "{\"draftVersion\":" + version + ",\"decision\":\"" + decision + "\",\"groupKey\":\"" + GROUP + "\","
                + "\"academicYear\":2026,\"searchable\":true,\"notes\":{\"afterReviewed\":true,\"beforeReviewed\":true,"
                + "\"tables\":{\"1\":{\"after\":" + table1After + ",\"before\":[]}}}}";
    }

    private Document save(String name, String groupKey, Integer academicYear) {
        Document doc = Document.create(admin, null, "f.pdf", name, 10L, "application/pdf",
                new DocumentSource(null, null, null, academicYear), null);
        doc.applyEdition(new DocumentEdition(groupKey, false));
        doc.completeProcessing(3, 10L);
        return documentRepository.save(doc);
    }

    // 보관 폴더에 원본 파일을 두고 그 위치를 기록한다
    private Document withOriginal(Document doc) {
        try {
            Path dir = Files.createDirectories(storage.resolve(String.valueOf(doc.getId())));
            Files.writeString(dir.resolve("f.pdf"), "가나대학 원본");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        doc.storeOriginal(doc.getId() + "/f.pdf");
        return documentRepository.save(doc);
    }

    private DocumentReview reload(DocumentReview found) {
        return reviewRepository.findById(found.getId()).orElseThrow();
    }

    private String bearer() {
        return "Bearer " + jwtProvider.generateToken(admin.getUsername(), User.Role.ADMIN.name(), admin.getId());
    }

    // 반영이 끝날 때까지 기다린다(5초)
    private DocumentChange await() {
        for (int i = 0; i < 100; i++) {
            List<DocumentChange> changes = changeRepository.findAll();
            if (!changes.isEmpty() && changes.get(0).getStatus() != DocumentChange.Status.APPLYING) {
                return changes.get(0);
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return fail("반영이 끝나지 않았습니다.");
    }
}

package com.documind.documind.domain.document.change;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentEdition;
import com.documind.documind.domain.document.DocumentProcessingStatus;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.DocumentSource;
import com.documind.documind.domain.document.change.DocumentChange.Method;
import com.documind.documind.domain.document.change.DocumentChange.Status;
import com.documind.documind.domain.document.change.DocumentChangeItem.Field;
import com.documind.documind.domain.document.change.DocumentChangeItem.IndexStatus;
import com.documind.documind.domain.document.notes.NotesLedger;
import com.documind.documind.domain.document.notes.NotesLedgerRepository;
import com.documind.documind.domain.document.notes.TableNote;
import com.documind.documind.domain.document.notes.TableNoteRepository;
import com.documind.documind.domain.document.review.DocumentReview;
import com.documind.documind.domain.document.review.DocumentReviewRepository;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentMetadata;
import com.documind.documind.global.infra.fastapi.FastApiIndexSummaryResponse;
import com.documind.documind.global.infra.fastapi.FastApiMetadataPatchResponse;
import com.documind.documind.global.infra.fastapi.FastApiTableCardRebuildResponse;
import com.documind.documind.global.infra.fastapi.FastApiUploadResponse;
import com.documind.documind.global.infra.fastapi.MetadataPatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.Resource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 반영 엔진(#350): 방법 고르기, DB 먼저 쓰고 비동기로 색인, 실패 처리, 동시 반영, 시작 때 처리, 색인 맞추기.
 * AI 서버는 모의 클라이언트다. 데이터는 지어낸 학교(가나대학)다.
 */
@SpringBootTest
@ActiveProfiles("test")
class DocumentChangeServiceTest {

    private static final String GROUP = "가나대학 장학금 안내";
    private static final String NOTE = "※ 장학금은 중복하여 받을 수 없음";

    @TempDir
    static Path storage;

    @DynamicPropertySource
    static void storageDir(DynamicPropertyRegistry registry) {
        registry.add("document.storage.dir", () -> storage.toString());
    }

    @MockitoBean
    private FastApiClient fastApiClient;

    @Autowired
    private DocumentChangeService changeService;

    @Autowired
    private DocumentChangeRecovery recovery;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DocumentChangeRepository changeRepository;

    @Autowired
    private DocumentChangeItemRepository itemRepository;

    @Autowired
    private NotesLedgerRepository ledgerRepository;

    @Autowired
    private TableNoteRepository noteRepository;

    @Autowired
    private DocumentReviewRepository reviewRepository;

    @Autowired
    private ChangeDocumentRepository changeDocumentRepository;

    private User admin;

    @BeforeEach
    void setUp() {
        admin = userRepository.save(User.create("admin", "encoded-password", User.Role.ADMIN));
        when(fastApiClient.uploadDocument(any(Resource.class), anyString(), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenReturn(new FastApiUploadResponse("success", "f.pdf", 4, 0));
        when(fastApiClient.patchMetadata(anyLong(), any(MetadataPatch.class)))
                .thenReturn(new FastApiMetadataPatchResponse("1", 3, Map.of(), List.of()));
        when(fastApiClient.rebuildTableCards(any()))
                .thenReturn(new FastApiTableCardRebuildResponse("success", 1, 1, 1, 1, List.of()));
        when(fastApiClient.getIndexSummary(anyLong())).thenAnswer(invocation -> summary(invocation.getArgument(0), false));
    }

    @AfterEach
    void tearDown() {
        itemRepository.deleteAll();
        reviewRepository.deleteAll();
        noteRepository.deleteAll();
        ledgerRepository.deleteAll();
        changeRepository.deleteAll();
        documentRepository.deleteAll();
        userRepository.deleteAll();
    }

    // ---- 방법 고르기(5-1절 표의 줄마다)

    @Test
    @DisplayName("대장이 바뀌면 다시 색인: DELETE 뒤 POST, POST에 대장 JSON과 묶음 값을 싣고 대장 줄을 DB에 쓴다")
    void notesLedger_reindexes() {
        Document doc = withOriginal(save("2026 장학금", GROUP, 2026));

        ChangeResult result = apply(ChangeTarget.of(doc.getId()).notesLedger(ledger(NOTE)));

        assertEquals(Method.REINDEX, result.method());
        DocumentChange change = await(result.changeId());
        assertEquals(Status.APPLIED, change.getStatus());
        InOrder order = inOrder(fastApiClient);
        order.verify(fastApiClient).deleteDocument(doc.getId());
        ArgumentCaptor<FastApiDocumentMetadata> metadata = ArgumentCaptor.forClass(FastApiDocumentMetadata.class);
        order.verify(fastApiClient).uploadDocument(any(Resource.class), eq("2026 장학금"), eq(doc.getId()), metadata.capture());
        assertEquals("{\"reviewed\":{\"after\":true,\"before\":false},\"tables\":{\"1\":{\"after\":[\"" + NOTE
                + "\"],\"before\":[]}}}", metadata.getValue().notesLedgerJson());
        assertEquals(GROUP, metadata.getValue().groupKey());
        Document saved = reload(doc);
        assertEquals(DocumentProcessingStatus.READY, saved.getProcessingStatus());
        assertEquals(4, saved.getChunkCount());
        assertEquals(0, saved.getNotesLedgerMissing());
        assertEquals(List.of(NOTE), noteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(doc.getId())
                .stream().map(TableNote::getLineText).toList());
        assertEquals(List.of(IndexStatus.DONE), statuses(change));
    }

    @Test
    @DisplayName("검색 제외가 바뀌면 다시 색인하고 POST에 바뀐 검색 제외 값을 싣는다")
    void searchExcluded_reindexes() {
        Document doc = withOriginal(save("2025 장학금", GROUP, 2025));

        ChangeResult result = apply(ChangeTarget.of(doc.getId()).searchExcluded(true));

        assertEquals(Method.REINDEX, result.method());
        assertEquals(Status.APPLIED, await(result.changeId()).getStatus());
        ArgumentCaptor<FastApiDocumentMetadata> metadata = ArgumentCaptor.forClass(FastApiDocumentMetadata.class);
        verify(fastApiClient).uploadDocument(any(Resource.class), anyString(), eq(doc.getId()), metadata.capture());
        assertTrue(metadata.getValue().searchExcluded());
        assertNull(metadata.getValue().notesLedgerJson());
        assertTrue(reload(doc).isSearchExcluded());
    }

    @Test
    @DisplayName("묶음 값만 바뀌면 메타데이터만 고치고 표 소개 글은 다시 만들지 않는다. 대표 표시가 꺼진 것도 항목으로 남는다")
    void groupKey_patchesMetadataOnly() {
        Document doc = save("2026 장학금", GROUP, 2026);
        doc.choosePrimary();
        documentRepository.save(doc);

        ChangeResult result = apply(ChangeTarget.of(doc.getId()).groupKey("가나대학 장학 안내"));

        assertEquals(Method.METADATA, result.method());
        DocumentChange change = await(result.changeId());
        assertEquals(Status.APPLIED, change.getStatus());
        verify(fastApiClient).patchMetadata(eq(doc.getId()), argThat(patch ->
                patch.toJson().equals("{\"group_key\":\"가나대학 장학 안내\"}")));
        verify(fastApiClient, never()).rebuildTableCards(any());
        verify(fastApiClient, never()).deleteDocument(anyLong());
        Map<Field, DocumentChangeItem> items = itemsByField(change);
        assertEquals(GROUP, items.get(Field.GROUP_KEY).getBeforeValue());
        assertEquals(IndexStatus.DONE, items.get(Field.GROUP_KEY).getIndexStatus());
        assertEquals("true", items.get(Field.YEAR_PRIMARY).getBeforeValue());
        assertEquals(IndexStatus.SKIPPED, items.get(Field.YEAR_PRIMARY).getIndexStatus());
        assertFalse(reload(doc).isYearPrimary());
    }

    @Test
    @DisplayName("학년도가 바뀌면 메타데이터를 고친 뒤 그 문서의 표 소개 글을 다시 만든다")
    void academicYear_patchesAndRebuildsCards() {
        Document doc = save("2026 장학금", GROUP, 2026);

        ChangeResult result = apply(ChangeTarget.of(doc.getId()).academicYear(2025));

        assertEquals(Status.APPLIED, await(result.changeId()).getStatus());
        InOrder order = inOrder(fastApiClient);
        order.verify(fastApiClient).patchMetadata(eq(doc.getId()), argThat(patch ->
                patch.toJson().equals("{\"academic_year\":2025}")));
        order.verify(fastApiClient).rebuildTableCards(List.of(doc.getId()));
        assertEquals(2025, reload(doc).getAcademicYear());
    }

    @Test
    @DisplayName("대표 문서만 바뀌면 DB만 고치고 AI 서버를 부르지 않으며 바로 반영됨이다")
    void yearPrimary_dbOnly() {
        Document doc = save("2026 장학금", GROUP, 2026);

        ChangeResult result = apply(ChangeTarget.of(doc.getId()).yearPrimary(true));

        assertEquals(Method.DB_ONLY, result.method());
        assertEquals(Status.APPLIED, result.status());
        assertEquals(Status.APPLIED, changeRepository.findById(result.changeId()).orElseThrow().getStatus());
        assertTrue(reload(doc).isYearPrimary());
        verifyNoInteractions(fastApiClient);
    }

    @Test
    @DisplayName("방법이 섞이면 MIXED이고 다시 색인 문서를 먼저, 메타데이터 문서를 다음에 넣는다")
    void mixed_reindexFirst() {
        Document metadataDoc = save("2025 장학금", GROUP, 2025);
        Document reindexDoc = withOriginal(save("2026 장학금", GROUP, 2026));

        ChangeResult result = apply(ChangeTarget.of(metadataDoc.getId()).groupKey("가나대학 장학 안내"),
                ChangeTarget.of(reindexDoc.getId()).notesLedger(ledger(NOTE)));

        assertEquals(Method.MIXED, result.method());
        assertEquals(Map.of(metadataDoc.getId(), Method.METADATA, reindexDoc.getId(), Method.REINDEX),
                result.documentMethods());
        assertEquals(Status.APPLIED, await(result.changeId()).getStatus());
        InOrder order = inOrder(fastApiClient);
        order.verify(fastApiClient).uploadDocument(any(Resource.class), anyString(), eq(reindexDoc.getId()),
                any(FastApiDocumentMetadata.class));
        order.verify(fastApiClient).patchMetadata(eq(metadataDoc.getId()), any(MetadataPatch.class));
    }

    @Test
    @DisplayName("검토 승인: 반영 중에는 검토 대기로 두고, 성공하면 승인됨이 되고 검토가 그 반영으로 닫힌다")
    void reviewApproval_approvesAfterIndexing() {
        Document doc = save("2026 장학금", null, 2026);
        doc.markPendingReview();
        withOriginal(documentRepository.save(doc));
        DocumentReview review = DocumentReview.open(doc.getId(), DocumentReview.Method.RULE);
        review.decide(DocumentReview.Decision.APPROVE, admin.getId());
        reviewRepository.save(review);

        ChangeResult result = changeService.apply(ChangeCommand.of(DocumentChange.Kind.REVIEW, "{}", admin.getId(),
                List.of(ChangeTarget.of(doc.getId()).groupKey(GROUP).searchExcluded(false)
                        .notesLedger(ledger(NOTE)).reviewStatus(DocumentReviewStatus.APPROVED)))
                .withReview(review.getId()));

        DocumentChange change = await(result.changeId());
        assertEquals(Status.APPLIED, change.getStatus());
        Document saved = reload(doc);
        assertEquals(DocumentReviewStatus.APPROVED, saved.getReviewStatus());
        assertEquals(GROUP, saved.getGroupKey());
        assertFalse(saved.isSearchExcluded());
        DocumentReview closed = reviewRepository.findById(review.getId()).orElseThrow();
        assertEquals(DocumentReview.State.CLOSED, closed.getState());
        assertEquals(change.getId(), closed.getChangeId());
        DocumentChangeItem status = itemsByField(change).get(Field.REVIEW_STATUS);
        assertEquals("PENDING", status.getBeforeValue());
        assertEquals("APPROVED", status.getAfterValue());
    }

    // ---- 실패 처리(5-3절 표의 줄마다)

    @Test
    @DisplayName("메타데이터 둘째 문서가 실패하면 첫째 문서를 앞 값으로 다시 PATCH하고 DB를 되돌려 FAILED로 끝낸다")
    void metadataFailure_rollsBackDoneDocuments() {
        Document first = save("2025 장학금", "가나대학 옛 묶음", 2025);
        Document second = save("2026 장학금", "가나대학 옛 묶음", 2026);
        when(fastApiClient.patchMetadata(eq(second.getId()), any(MetadataPatch.class)))
                .thenThrow(new CustomException(ErrorCode.FASTAPI_UNAVAILABLE));

        ChangeResult result = apply(ChangeTarget.of(first.getId()).groupKey(GROUP),
                ChangeTarget.of(second.getId()).groupKey(GROUP));

        DocumentChange change = await(result.changeId());
        assertEquals(Status.FAILED, change.getStatus());
        assertTrue(change.getError().contains(String.valueOf(second.getId())));
        verify(fastApiClient).patchMetadata(eq(first.getId()), argThat(patch ->
                patch.toJson().equals("{\"group_key\":\"가나대학 옛 묶음\"}")));
        assertEquals("가나대학 옛 묶음", reload(first).getGroupKey());
        assertEquals("가나대학 옛 묶음", reload(second).getGroupKey());
        assertTrue(statuses(change).stream().allMatch(status -> status == IndexStatus.ROLLED_BACK));
    }

    @Test
    @DisplayName("되돌림 PATCH까지 실패하면 MISMATCH로 남기고 되돌리지 못한 문서 항목은 FAILED다")
    void rollbackFailure_leavesMismatch() {
        Document first = save("2025 장학금", "가나대학 옛 묶음", 2025);
        Document second = save("2026 장학금", "가나대학 옛 묶음", 2026);
        when(fastApiClient.patchMetadata(eq(first.getId()), any(MetadataPatch.class)))
                .thenReturn(new FastApiMetadataPatchResponse("1", 3, Map.of(), List.of()))
                .thenThrow(new CustomException(ErrorCode.FASTAPI_UNAVAILABLE));
        when(fastApiClient.patchMetadata(eq(second.getId()), any(MetadataPatch.class)))
                .thenThrow(new CustomException(ErrorCode.FASTAPI_UNAVAILABLE));

        ChangeResult result = apply(ChangeTarget.of(first.getId()).groupKey(GROUP),
                ChangeTarget.of(second.getId()).groupKey(GROUP));

        DocumentChange change = await(result.changeId());
        assertEquals(Status.MISMATCH, change.getStatus());
        assertEquals("가나대학 옛 묶음", reload(first).getGroupKey());
        assertTrue(statuses(change).contains(IndexStatus.FAILED));
    }

    @Test
    @DisplayName("다시 색인 POST가 실패하면 옛 대장으로 복구 POST하고 DB 대장을 옛 줄로 되돌려 FAILED로 끝낸다")
    void reindexFailure_restoresOldLedger() {
        Document doc = withOriginal(save("2026 장학금", GROUP, 2026));
        ledgerRepository.save(NotesLedger.of(doc.getId(), true, false, NotesLedger.Origin.IMPORTED, null));
        noteRepository.save(TableNote.of(doc.getId(), 1, TableNote.Side.AFTER, 0, "※ 옛 주석", TableNote.Source.IMPORTED));
        when(fastApiClient.uploadDocument(any(Resource.class), anyString(), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenThrow(new CustomException(ErrorCode.FASTAPI_TIMEOUT))
                .thenReturn(new FastApiUploadResponse("success", "f.pdf", 5, 0));

        ChangeResult result = apply(ChangeTarget.of(doc.getId()).notesLedger(ledger(NOTE)));

        DocumentChange change = await(result.changeId());
        assertEquals(Status.FAILED, change.getStatus());
        ArgumentCaptor<FastApiDocumentMetadata> metadata = ArgumentCaptor.forClass(FastApiDocumentMetadata.class);
        verify(fastApiClient, times(2)).uploadDocument(any(Resource.class), anyString(), eq(doc.getId()), metadata.capture());
        verify(fastApiClient, times(2)).deleteDocument(doc.getId());
        assertTrue(metadata.getAllValues().get(1).notesLedgerJson().contains("※ 옛 주석"));
        List<TableNote> notes = noteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(doc.getId());
        assertEquals(List.of("※ 옛 주석"), notes.stream().map(TableNote::getLineText).toList());
        assertEquals(TableNote.Source.IMPORTED, notes.get(0).getSource());
        assertEquals(NotesLedger.Origin.IMPORTED, ledgerRepository.findById(doc.getId()).orElseThrow().getOrigin());
        Document saved = reload(doc);
        assertEquals(DocumentProcessingStatus.READY, saved.getProcessingStatus());
        assertEquals(5, saved.getChunkCount());
    }

    @Test
    @DisplayName("AI 서버가 문서를 읽지 못하면(422) 복구 POST 없이 문서는 FAILED, 반영은 MISMATCH다")
    void unreadable_noRecoveryPost() {
        Document doc = withOriginal(save("2026 장학금", GROUP, 2026));
        when(fastApiClient.uploadDocument(any(Resource.class), anyString(), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenThrow(new CustomException(ErrorCode.DOCUMENT_UNREADABLE, "암호가 걸린 문서예요."));

        ChangeResult result = apply(ChangeTarget.of(doc.getId()).notesLedger(ledger(NOTE)));

        assertEquals(Status.MISMATCH, await(result.changeId()).getStatus());
        verify(fastApiClient, times(1)).uploadDocument(any(Resource.class), anyString(), anyLong(),
                any(FastApiDocumentMetadata.class));
        assertEquals(DocumentProcessingStatus.FAILED, reload(doc).getProcessingStatus());
    }

    @Test
    @DisplayName("다시 색인할 문서에 원본이 없으면 409이고 아무것도 바꾸지 않는다")
    void missingOriginal_rejected() {
        Document doc = save("2026 장학금", GROUP, 2026);

        CustomException error = assertThrows(CustomException.class, () ->
                apply(ChangeTarget.of(doc.getId()).groupKey("가나대학 장학 안내").notesLedger(ledger(NOTE))));

        assertEquals(ErrorCode.ORIGINAL_FILE_MISSING, error.getErrorCode());
        assertEquals(GROUP, reload(doc).getGroupKey());
        assertEquals(0, changeRepository.count());
        assertTrue(ledgerRepository.findById(doc.getId()).isEmpty());
    }

    // ---- 동시성과 시작 때 처리

    @Test
    @DisplayName("같은 문서가 든 반영이 진행 중이면 409 CHANGE_IN_PROGRESS다")
    void concurrentChange_rejected() {
        Document doc = save("2026 장학금", GROUP, 2026);
        DocumentChange running = changeRepository.save(DocumentChange.start(DocumentChange.Kind.MOVE, Method.METADATA,
                "{}", admin.getId()));
        itemRepository.save(DocumentChangeItem.of(running.getId(), doc.getId(), Field.GROUP_KEY, GROUP, "다른 묶음",
                IndexStatus.PENDING));

        CustomException error = assertThrows(CustomException.class, () ->
                apply(ChangeTarget.of(doc.getId()).academicYear(2025)));

        assertEquals(ErrorCode.CHANGE_IN_PROGRESS, error.getErrorCode());
        assertEquals(2026, reload(doc).getAcademicYear());
    }

    @Test
    @DisplayName("서버가 다시 뜨면 진행 중으로 남은 반영을 MISMATCH로 바꾸고 넣지 못한 항목은 FAILED, 다시 색인 중이던 문서는 FAILED다")
    void startup_marksInterruptedChanges() {
        Document doc = withOriginal(save("2026 장학금", GROUP, 2026));
        changeDocumentRepository.updateProcessingStatus(List.of(doc.getId()), DocumentProcessingStatus.PROCESSING);
        DocumentChange running = changeRepository.save(DocumentChange.start(DocumentChange.Kind.REVIEW, Method.REINDEX,
                "{}", admin.getId()));
        itemRepository.save(DocumentChangeItem.of(running.getId(), doc.getId(), Field.SEARCH_EXCLUDED, "false", "true",
                IndexStatus.PENDING));
        DocumentChange finished = changeRepository.save(DocumentChange.start(DocumentChange.Kind.MOVE, Method.METADATA,
                "{}", admin.getId()));
        finished.markApplied();
        changeRepository.save(finished);

        recovery.markInterrupted();

        assertEquals(Status.MISMATCH, changeRepository.findById(running.getId()).orElseThrow().getStatus());
        assertEquals(Status.APPLIED, changeRepository.findById(finished.getId()).orElseThrow().getStatus());
        assertEquals(List.of(IndexStatus.FAILED), statuses(running));
        assertEquals(DocumentProcessingStatus.FAILED, reload(doc).getProcessingStatus());
    }

    // ---- 색인 맞추기(19번)

    @Test
    @DisplayName("색인 맞추기: 원본이 있으면 DB 값으로 다시 색인, 없으면 묶음과 학년도를 PATCH하고 표 소개 글을 다시 만든다")
    void syncIndex_pushesDbValues() {
        Document withFile = withOriginal(save("2026 장학금", GROUP, 2026));
        Document withoutFile = save("2025 장학금", GROUP, 2025);

        ChangeResult result = changeService.syncIndex(List.of(withFile.getId(), withoutFile.getId()), admin.getId());

        DocumentChange change = await(result.changeId());
        assertEquals(DocumentChange.Kind.INDEX_SYNC, change.getKind());
        assertEquals(Status.APPLIED, change.getStatus());
        verify(fastApiClient).deleteDocument(withFile.getId());
        verify(fastApiClient).uploadDocument(any(Resource.class), anyString(), eq(withFile.getId()),
                any(FastApiDocumentMetadata.class));
        verify(fastApiClient).patchMetadata(eq(withoutFile.getId()), argThat(patch ->
                patch.toJson().equals("{\"group_key\":\"" + GROUP + "\",\"academic_year\":2025}")));
        verify(fastApiClient).rebuildTableCards(List.of(withoutFile.getId()));
        assertEquals(GROUP, reload(withoutFile).getGroupKey());
    }

    @Test
    @DisplayName("색인 맞추기: DB에 대장이 없고 색인에만 대장 표시가 있거나 확인하지 못한 문서는 다시 색인하지 않고 PATCH만 하며 "
            + "대장 항목에 LEDGER_KEPT를 남긴다. DB에 대장이 있으면 색인 요약을 읽지 않고 다시 색인한다")
    void syncIndex_keepsIndexOnlyLedger() {
        Document indexOnly = withOriginal(save("2026 장학금", GROUP, 2026));
        Document stored = withOriginal(save("2025 장학금", GROUP, 2025));
        Document unread = withOriginal(save("2024 장학금", GROUP, 2024));
        ledgerRepository.save(NotesLedger.of(stored.getId(), true, false, NotesLedger.Origin.IMPORTED, null));
        when(fastApiClient.getIndexSummary(indexOnly.getId())).thenReturn(summary(indexOnly.getId(), true));
        when(fastApiClient.getIndexSummary(unread.getId())).thenThrow(new CustomException(ErrorCode.FASTAPI_TIMEOUT));

        ChangeResult result = changeService.syncIndex(List.of(indexOnly.getId(), stored.getId(), unread.getId()),
                admin.getId());

        assertEquals(Status.APPLIED, await(result.changeId()).getStatus());
        assertEquals(Method.METADATA, result.documentMethods().get(indexOnly.getId()));
        assertEquals(Method.REINDEX, result.documentMethods().get(stored.getId()));
        assertEquals(Method.METADATA, result.documentMethods().get(unread.getId()));
        verify(fastApiClient, never()).deleteDocument(indexOnly.getId());
        verify(fastApiClient, never()).deleteDocument(unread.getId());
        verify(fastApiClient).deleteDocument(stored.getId());
        verify(fastApiClient, never()).getIndexSummary(stored.getId());
        verify(fastApiClient).patchMetadata(eq(indexOnly.getId()), any(MetadataPatch.class));
        Map<Long, Map<DocumentChangeItem.Field, DocumentChangeItem.IndexStatus>> statuses = new HashMap<>();
        itemRepository.findAllByChangeIdOrderByIdAsc(result.changeId()).forEach(item -> statuses
                .computeIfAbsent(item.getDocumentId(), id -> new HashMap<>())
                .put(item.getField(), item.getIndexStatus()));
        assertEquals(Map.of(DocumentChangeItem.Field.GROUP_KEY, DocumentChangeItem.IndexStatus.DONE,
                DocumentChangeItem.Field.ACADEMIC_YEAR, DocumentChangeItem.IndexStatus.DONE,
                DocumentChangeItem.Field.NOTES_LEDGER, DocumentChangeItem.IndexStatus.LEDGER_KEPT),
                statuses.get(indexOnly.getId()));
        assertEquals(DocumentChangeItem.IndexStatus.LEDGER_KEPT,
                statuses.get(unread.getId()).get(DocumentChangeItem.Field.NOTES_LEDGER));
        assertEquals(DocumentChangeItem.IndexStatus.DONE,
                statuses.get(stored.getId()).get(DocumentChangeItem.Field.NOTES_LEDGER));
    }

    @Test
    @DisplayName("색인 맞추기: 없는 문서가 있으면 404이고 기록을 남기지 않는다")
    void syncIndex_unknownDocument() {
        CustomException error = assertThrows(CustomException.class, () ->
                changeService.syncIndex(List.of(987654L), admin.getId()));

        assertEquals(ErrorCode.DOCUMENT_NOT_FOUND, error.getErrorCode());
        assertEquals(0, changeRepository.count());
    }

    // ---- 도우미

    private static FastApiIndexSummaryResponse summary(Long documentId, boolean notesReviewed) {
        return new FastApiIndexSummaryResponse(documentId, Map.of("documents", 3), List.of(GROUP), List.of(2026), false,
                notesReviewed);
    }

    private ChangeResult apply(ChangeTarget... targets) {
        return changeService.apply(ChangeCommand.of(DocumentChange.Kind.MOVE, "{}", admin.getId(), List.of(targets)));
    }

    private static LedgerSnapshot ledger(String afterLine) {
        return LedgerSnapshot.of(NotesLedger.Origin.REVIEW, true, false,
                List.of(new LedgerSnapshot.Line(1, TableNote.Side.AFTER, 0, afterLine, TableNote.Source.ADMIN)));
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

    private Document reload(Document doc) {
        return documentRepository.findById(doc.getId()).orElseThrow();
    }

    // 비동기 색인이 끝날 때까지 기다린다(5초)
    private DocumentChange await(Long changeId) {
        for (int i = 0; i < 100; i++) {
            DocumentChange change = changeRepository.findById(changeId).orElseThrow();
            if (change.getStatus() != Status.APPLYING) {
                return change;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return fail("반영이 끝나지 않았습니다. changeId=" + changeId);
    }

    private List<IndexStatus> statuses(DocumentChange change) {
        return itemRepository.findAllByChangeIdOrderByIdAsc(change.getId()).stream()
                .map(DocumentChangeItem::getIndexStatus).toList();
    }

    private Map<Field, DocumentChangeItem> itemsByField(DocumentChange change) {
        return itemRepository.findAllByChangeIdOrderByIdAsc(change.getId()).stream()
                .collect(java.util.stream.Collectors.toMap(DocumentChangeItem::getField, item -> item));
    }
}

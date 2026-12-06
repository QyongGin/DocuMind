package com.documind.documind.domain.document.change;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentEdition;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.DocumentSource;
import com.documind.documind.domain.document.change.DocumentChange.Kind;
import com.documind.documind.domain.document.change.DocumentChange.Method;
import com.documind.documind.domain.document.change.DocumentChange.Status;
import com.documind.documind.domain.document.notes.NotesLedgerRepository;
import com.documind.documind.domain.document.notes.TableNote;
import com.documind.documind.domain.document.notes.TableNoteRepository;
import com.documind.documind.domain.document.review.DocumentReview;
import com.documind.documind.domain.document.review.DocumentReviewRepository;
import com.documind.documind.domain.document.review.ReviewDraft;
import com.documind.documind.global.auth.JwtProvider;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentMetadata;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.Resource;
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

import static org.hamcrest.Matchers.is;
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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 되돌리기와 반영 목록(#351): 직전 반영만 되돌림, 승인 되돌리면 검토 대기, 되돌릴 수 없는 종류. 데이터는 지어낸 학교(가나대학)다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DocumentRevertTest {

    private static final String GROUP = "가나대학 장학금 안내";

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
    private DocumentChangeService changeService;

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

    @Test
    @DisplayName("묶음 반영을 되돌리면 앞 값으로 PATCH하고, 되돌린 반영은 REVERTED, 새 반영은 REVERT다")
    void revert_restoresGroupKey() {
        Document doc = save("2026 장학금", "가나대학 옛 묶음", 2026);
        Long moved = applied(ChangeTarget.of(doc.getId()).groupKey(GROUP));

        ChangeResult result = changeService.revert(moved, admin.getId());

        DocumentChange revert = await(result.changeId());
        assertEquals(Status.APPLIED, revert.getStatus());
        assertEquals(Kind.REVERT, revert.getKind());
        assertEquals(moved, revert.getRevertsChangeId());
        assertEquals(Status.REVERTED, changeRepository.findById(moved).orElseThrow().getStatus());
        assertEquals("가나대학 옛 묶음", reload(doc).getGroupKey());
        verify(fastApiClient).patchMetadata(eq(doc.getId()), argThat(patch ->
                patch.toJson().equals("{\"group_key\":\"가나대학 옛 묶음\"}")));
    }

    @Test
    @DisplayName("같은 문서를 건드린 더 최근 반영이 있으면 409 CHANGE_NOT_LATEST이고 막는 반영 번호를 준다")
    void revert_onlyLatest() {
        Document doc = save("2026 장학금", "가나대학 옛 묶음", 2026);
        Long first = applied(ChangeTarget.of(doc.getId()).groupKey(GROUP));
        Long second = applied(ChangeTarget.of(doc.getId()).yearPrimary(true));

        CustomException error = assertThrows(CustomException.class, () -> changeService.revert(first, admin.getId()));

        assertEquals(ErrorCode.CHANGE_NOT_LATEST, error.getErrorCode());
        assertEquals(second, error.getDetail().get("blockingChangeId"));
        assertFalse(changeService.find(first).revertible());
        assertTrue(changeService.find(second).revertible());
    }

    @Test
    @DisplayName("되돌리기 명령은 문서를 잠근 뒤 다시 본다: 그 사이 새 반영이 끼었거나 이미 되돌렸으면 막는다")
    void revertCommand_recheckedUnderLock() {
        Document doc = save("2026 장학금", "가나대학 옛 묶음", 2026);
        Long first = applied(ChangeTarget.of(doc.getId()).groupKey(GROUP));
        Long second = applied(ChangeTarget.of(doc.getId()).yearPrimary(true));
        ChangeCommand stale = ChangeCommand.of(Kind.REVERT, "{}", admin.getId(),
                List.of(ChangeTarget.of(doc.getId()).groupKey("가나대학 옛 묶음"))).reverting(first);

        CustomException notLatest = assertThrows(CustomException.class, () -> changeService.apply(stale));
        assertEquals(ErrorCode.CHANGE_NOT_LATEST, notLatest.getErrorCode());
        assertEquals(second, notLatest.getDetail().get("blockingChangeId"));

        await(changeService.revert(second, admin.getId()).changeId());
        ChangeCommand twice = ChangeCommand.of(Kind.REVERT, "{}", admin.getId(),
                List.of(ChangeTarget.of(doc.getId()).yearPrimary(false))).reverting(second);
        CustomException reverted = assertThrows(CustomException.class, () -> changeService.apply(twice));
        assertEquals(ErrorCode.CHANGE_NOT_REVERTIBLE, reverted.getErrorCode());
        assertEquals(GROUP, reload(doc).getGroupKey());
    }

    @Test
    @DisplayName("승인 반영을 되돌리면 검색 제외로 다시 색인하고 검토 대기, 묶음 없음이 되며 검토가 다시 열린다. 새 검토의 초안은 "
            + "되돌린 반영의 뒤 값(승인한 초안)이다")
    void revert_approvalBackToPending() {
        Document doc = save("2026 장학금", null, 2026);
        doc.markPendingReview();
        withOriginal(documentRepository.save(doc));
        String draft = new ReviewDraft(GROUP, List.of(), 2026, false, true, new ReviewDraft.Notes(true, false,
                Map.of(1, new ReviewDraft.Table(List.of(new ReviewDraft.Line(1, "※ 가나대학 주석",
                        TableNote.Source.ADMIN)), List.of())))).toJson();
        Long approved = await(changeService.apply(ChangeCommand.of(Kind.REVIEW, draft, admin.getId(),
                List.of(ChangeTarget.of(doc.getId()).groupKey(GROUP).searchExcluded(false)
                        .reviewStatus(DocumentReviewStatus.APPROVED)))).changeId()).getId();
        assertEquals(DocumentReviewStatus.APPROVED, reload(doc).getReviewStatus());

        DocumentChange revert = await(changeService.revert(approved, admin.getId()).changeId());

        assertEquals(Status.APPLIED, revert.getStatus());
        assertEquals(Method.REINDEX, revert.getMethod());
        Document saved = reload(doc);
        assertEquals(DocumentReviewStatus.PENDING, saved.getReviewStatus());
        assertNull(saved.getGroupKey());
        assertTrue(saved.isSearchExcluded());
        ArgumentCaptor<FastApiDocumentMetadata> metadata = ArgumentCaptor.forClass(FastApiDocumentMetadata.class);
        verify(fastApiClient, times(2)).uploadDocument(any(Resource.class), anyString(), eq(doc.getId()),
                metadata.capture());
        assertTrue(metadata.getAllValues().get(1).searchExcluded());
        DocumentReview reopened = reviewRepository.findByDocumentIdAndState(doc.getId(), DocumentReview.State.OPEN)
                .orElseThrow();
        assertEquals(ReviewDraft.read(draft), ReviewDraft.read(reopened.getDraftJson()));
        assertEquals(1, reopened.getDraftVersion());
    }

    @Test
    @DisplayName("검토 반영이 아닌 반영의 요청 본문은 초안이 아니므로 되돌린 뒤 새 검토의 초안으로 쓰지 않는다")
    void revert_nonReviewKind_opensEmptyDraft() {
        Document doc = save("2026 장학금", null, 2026);
        doc.markPendingReview();
        withOriginal(documentRepository.save(doc));
        Long applied = await(changeService.apply(ChangeCommand.of(Kind.MOVE, "{\"type\":\"MOVE\"}", admin.getId(),
                List.of(ChangeTarget.of(doc.getId()).groupKey(GROUP).searchExcluded(false)
                        .reviewStatus(DocumentReviewStatus.APPROVED)))).changeId()).getId();

        await(changeService.revert(applied, admin.getId()).changeId());

        DocumentReview reopened = reviewRepository.findByDocumentIdAndState(doc.getId(), DocumentReview.State.OPEN)
                .orElseThrow();
        assertNull(reopened.getDraftJson());
    }

    @Test
    @DisplayName("검토를 거치지 않은 문서의 승인을 되돌리면 검토 상태가 다시 비고 검색 제외는 그대로다")
    void revert_approvalOfExistingDocument() {
        Document doc = save("2026 장학금", "가나대학 옛 묶음", 2026);
        Long approved = applied(ChangeTarget.of(doc.getId()).groupKey(GROUP).reviewStatus(DocumentReviewStatus.APPROVED));

        await(changeService.revert(approved, admin.getId()).changeId());

        Document saved = reload(doc);
        assertNull(saved.getReviewStatus());
        assertFalse(saved.isSearchExcluded());
        assertEquals("가나대학 옛 묶음", saved.getGroupKey());
    }

    @Test
    @DisplayName("대장 넣기와 색인 맞추기, 반영되지 않은 기록은 되돌릴 수 없고 없는 기록은 404다")
    void revert_notRevertible() {
        Document doc = save("2026 장학금", GROUP, 2026);
        DocumentChange imported = DocumentChange.start(Kind.IMPORT, Method.DB_ONLY, "{}", admin.getId());
        imported.markApplied();
        changeRepository.save(imported);
        Long synced = await(changeService.syncIndex(List.of(doc.getId()), admin.getId()).changeId()).getId();
        DocumentChange failed = DocumentChange.start(Kind.MOVE, Method.METADATA, "{}", admin.getId());
        failed.markFailed("가나대학 시험 실패");
        changeRepository.save(failed);

        for (Long id : List.of(imported.getId(), synced, failed.getId())) {
            CustomException error = assertThrows(CustomException.class, () -> changeService.revert(id, admin.getId()));
            assertEquals(ErrorCode.CHANGE_NOT_REVERTIBLE, error.getErrorCode());
        }
        CustomException missing = assertThrows(CustomException.class, () -> changeService.revert(987654L, admin.getId()));
        assertEquals(ErrorCode.CHANGE_NOT_FOUND, missing.getErrorCode());
    }

    @Test
    @DisplayName("되돌리기 API는 202와 새 반영 번호를 주고, 반영 목록은 최신순이며 문서로 거른다")
    void revertAndListApi() throws Exception {
        Document doc = save("2026 장학금", "가나대학 옛 묶음", 2026);
        Document other = save("2025 장학금", GROUP, 2025);
        Long moved = applied(ChangeTarget.of(doc.getId()).groupKey(GROUP));
        Long otherChange = applied(ChangeTarget.of(other.getId()).yearPrimary(true));

        mockMvc.perform(post("/api/admin/changes/" + moved + "/revert").header("Authorization", bearer()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.revertsChangeId", is(moved.intValue())))
                .andExpect(jsonPath("$.data.status", is("APPLYING")));
        waitIdle();

        mockMvc.perform(get("/api/admin/changes").param("documentId", String.valueOf(doc.getId()))
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total", is(2)))
                .andExpect(jsonPath("$.data.changes[0].kind", is("REVERT")))
                .andExpect(jsonPath("$.data.changes[0].revertible", is(true)))
                .andExpect(jsonPath("$.data.changes[1].id", is(moved.intValue())))
                .andExpect(jsonPath("$.data.changes[1].status", is("REVERTED")))
                .andExpect(jsonPath("$.data.changes[1].revertible", is(false)));
        mockMvc.perform(get("/api/admin/changes").param("groupKey", GROUP).header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total", is(3)));
        mockMvc.perform(get("/api/admin/changes").header("Authorization", bearer()))
                .andExpect(jsonPath("$.data.changes[1].id", is(otherChange.intValue())));
    }

    // ---- 도우미

    // 반영하고 끝날 때까지 기다린다
    private Long applied(ChangeTarget target) {
        ChangeResult result = changeService.apply(ChangeCommand.of(Kind.MOVE, "{}", admin.getId(), List.of(target)));
        DocumentChange change = await(result.changeId());
        assertEquals(Status.APPLIED, change.getStatus());
        return change.getId();
    }

    private Document save(String name, String groupKey, Integer academicYear) {
        Document doc = Document.create(admin, null, "f.pdf", name, 10L, "application/pdf",
                new DocumentSource(null, null, null, academicYear), null);
        doc.applyEdition(new DocumentEdition(groupKey, false));
        doc.completeProcessing(3, 10L);
        return documentRepository.save(doc);
    }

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

    private DocumentChange await(Long changeId) {
        for (int i = 0; i < 100; i++) {
            DocumentChange change = changeRepository.findById(changeId).orElseThrow();
            if (change.getStatus() != Status.APPLYING) {
                return change;
            }
            sleep();
        }
        return fail("반영이 끝나지 않았습니다. changeId=" + changeId);
    }

    private void waitIdle() {
        for (int i = 0; i < 100 && !changeRepository.findAllByStatus(Status.APPLYING).isEmpty(); i++) {
            sleep();
        }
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

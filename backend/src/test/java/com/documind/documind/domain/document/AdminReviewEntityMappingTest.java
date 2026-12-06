package com.documind.documind.domain.document;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.change.DocumentChange;
import com.documind.documind.domain.document.change.DocumentChangeItem;
import com.documind.documind.domain.document.change.DocumentChangeItemRepository;
import com.documind.documind.domain.document.change.DocumentChangeRepository;
import com.documind.documind.domain.document.check.CheckRun;
import com.documind.documind.domain.document.check.CheckRunRepository;
import com.documind.documind.domain.document.notes.NotesLedger;
import com.documind.documind.domain.document.notes.NotesLedgerRepository;
import com.documind.documind.domain.document.notes.TableNote;
import com.documind.documind.domain.document.notes.TableNoteRepository;
import com.documind.documind.domain.document.review.DocumentReview;
import com.documind.documind.domain.document.review.DocumentReviewRepository;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 관리자 문서 검토 표의 엔티티 매핑과 저장소 조회 테스트(H2). MySQL 마이그레이션은 V10을 컨테이너에 올려 따로 확인한다.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AdminReviewEntityMappingTest {

    @Autowired
    private EntityManager entityManager;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private DocumentRepository documentRepository;
    @Autowired
    private DocumentReviewRepository reviewRepository;
    @Autowired
    private NotesLedgerRepository ledgerRepository;
    @Autowired
    private TableNoteRepository tableNoteRepository;
    @Autowired
    private DocumentChangeRepository changeRepository;
    @Autowired
    private DocumentChangeItemRepository changeItemRepository;
    @Autowired
    private CheckRunRepository checkRunRepository;

    private User admin;
    private Document document;

    @BeforeEach
    void setUp() {
        admin = userRepository.save(User.create("gana-admin", "encoded-password", User.Role.ADMIN));
        document = Document.create(admin, null, "stored.pdf", "가나대학_2026학년도_장학금_안내.pdf", 100L,
                "application/pdf", new DocumentSource(null, null, null, 2026), null);
        document.markPendingReview();
        document.storeOriginal("1/가나대학_2026학년도_장학금_안내.pdf");
        document.recordNotesLedgerMissing(0);
        documentRepository.save(document);
    }

    @Test
    @DisplayName("documents 새 칸을 저장하고 읽는다")
    void documentColumns() {
        flushAndClear();

        Document found = documentRepository.findById(document.getId()).orElseThrow();
        assertEquals(DocumentReviewStatus.PENDING, found.getReviewStatus());
        assertEquals("1/가나대학_2026학년도_장학금_안내.pdf", found.getStoredFilePath());
        assertFalse(found.isYearPrimary());
        assertEquals(0, found.getNotesLedgerMissing());
        assertTrue(found.isSearchExcluded());
    }

    @Test
    @DisplayName("검토: 열린 검토를 문서로 찾고, 후보와 초안 JSON, 결정과 닫기를 저장한다")
    void documentReview() {
        DocumentReview review = reviewRepository.save(DocumentReview.open(document.getId(), DocumentReview.Method.RULE));
        review.startCandidates();
        review.completeCandidates("{\"groups\": []}");
        review.saveDraft("{\"groupKey\": \"가나대학 장학금 안내\"}", 0);
        flushAndClear();

        DocumentReview open = reviewRepository.findByDocumentIdAndState(document.getId(), DocumentReview.State.OPEN)
                .orElseThrow();
        assertEquals(DocumentReview.CandidatesStatus.READY, open.getCandidatesStatus());
        assertTrue(open.getCandidatesJson().contains("groups"));
        assertTrue(open.getDraftJson().contains("가나대학 장학금 안내"));
        assertEquals(1, open.getDraftVersion());
        assertNotNull(open.getCreatedAt());
        assertNotNull(open.getUpdatedAt());

        open.decide(DocumentReview.Decision.APPROVE, admin.getId());
        open.close(null);
        flushAndClear();

        assertTrue(reviewRepository.findByDocumentIdAndState(document.getId(), DocumentReview.State.OPEN).isEmpty());
        DocumentReview closed = reviewRepository.findById(open.getId()).orElseThrow();
        assertEquals(DocumentReview.Decision.APPROVE, closed.getDecision());
        assertEquals(admin.getId(), closed.getDecidedBy());
        assertNotNull(closed.getDecidedAt());
    }

    @Test
    @DisplayName("검토 초안: 판 번호가 다르면 REVIEW_DRAFT_STALE, 후보 실패 이유는 500자로 자른다")
    void reviewDraftVersionAndFailure() {
        DocumentReview review = DocumentReview.open(document.getId(), DocumentReview.Method.RULE);
        review.saveDraft("{}", 0);

        assertEquals(ErrorCode.REVIEW_DRAFT_STALE,
                assertThrows(CustomException.class, () -> review.saveDraft("{\"x\": 1}", 0)).getErrorCode());
        assertEquals("{}", review.getDraftJson());

        review.failCandidates("가".repeat(600));
        assertEquals(DocumentReview.CandidatesStatus.FAILED, review.getCandidatesStatus());
        assertEquals(500, review.getCandidatesError().length());
    }

    @Test
    @DisplayName("주석 대장: 문서마다 한 장, 줄은 표 번호, 쪽, 순서대로 읽는다")
    void notesLedgerAndTableNotes() {
        ledgerRepository.save(NotesLedger.of(document.getId(), true, false, NotesLedger.Origin.IMPORTED, null));
        tableNoteRepository.saveAll(List.of(
                TableNote.of(document.getId(), 2, TableNote.Side.AFTER, 0, "※ 장학금은 학기마다 신청", TableNote.Source.IMPORTED),
                TableNote.of(document.getId(), 1, TableNote.Side.AFTER, 1, "※ 문의: 학생지원팀", TableNote.Source.RULE),
                TableNote.of(document.getId(), 1, TableNote.Side.AFTER, 0, "※ 회원은 3월 기준", TableNote.Source.ADMIN),
                TableNote.of(document.getId(), 1, TableNote.Side.BEFORE, 0, "(단위: 원)", TableNote.Source.INHERITED)));
        flushAndClear();

        NotesLedger ledger = ledgerRepository.findById(document.getId()).orElseThrow();
        assertTrue(ledger.isAfterReviewed());
        assertFalse(ledger.isBeforeReviewed());
        assertEquals(NotesLedger.Origin.IMPORTED, ledger.getOrigin());
        assertNotNull(ledger.getUpdatedAt());
        List<String> lines = tableNoteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(
                document.getId()).stream().map(TableNote::getLineText).toList();
        assertEquals(List.of("※ 회원은 3월 기준", "※ 문의: 학생지원팀", "(단위: 원)", "※ 장학금은 학기마다 신청"), lines);

        tableNoteRepository.deleteAllByDocumentId(document.getId());
        flushAndClear();
        assertTrue(tableNoteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(document.getId())
                .isEmpty());
    }

    @Test
    @DisplayName("변경 기록: 반영 하나와 문서별 전후 값을 저장하고 상태를 바꾼다")
    void documentChangeAndItems() {
        DocumentChange change = changeRepository.save(DocumentChange.start(DocumentChange.Kind.REVIEW,
                DocumentChange.Method.REINDEX, "{\"documentId\": 1}", admin.getId()));
        changeItemRepository.saveAll(List.of(
                DocumentChangeItem.of(change.getId(), document.getId(), DocumentChangeItem.Field.GROUP_KEY,
                        null, "가나대학 장학금 안내", DocumentChangeItem.IndexStatus.PENDING),
                DocumentChangeItem.of(change.getId(), document.getId(), DocumentChangeItem.Field.YEAR_PRIMARY,
                        "false", "true", DocumentChangeItem.IndexStatus.SKIPPED)));
        change.recordPreview("{\"tablesBefore\": 4, \"tablesAfter\": 6}");
        change.markApplied();
        flushAndClear();

        DocumentChange found = changeRepository.findById(change.getId()).orElseThrow();
        assertEquals(DocumentChange.Status.APPLIED, found.getStatus());
        assertEquals(DocumentChange.Kind.REVIEW, found.getKind());
        assertNotNull(found.getCreatedAt());
        assertNotNull(found.getFinishedAt());
        assertTrue(found.getPreviewJson().contains("tablesAfter"));
        List<DocumentChangeItem> items = changeItemRepository.findAllByChangeIdOrderByIdAsc(change.getId());
        assertEquals(2, items.size());
        assertNull(items.getFirst().getBeforeValue());
        assertEquals("가나대학 장학금 안내", items.getFirst().getAfterValue());

        items.getFirst().markIndexStatus(DocumentChangeItem.IndexStatus.DONE);
        DocumentChange revert = changeRepository.save(DocumentChange.startRevert(found.getId(),
                DocumentChange.Method.REINDEX, "{}", admin.getId()));
        revert.markFailed("가나대학 문서 1: AI 서버 응답 없음");
        flushAndClear();

        assertEquals(DocumentChangeItem.IndexStatus.DONE,
                changeItemRepository.findById(items.getFirst().getId()).orElseThrow().getIndexStatus());
        DocumentChange failed = changeRepository.findById(revert.getId()).orElseThrow();
        assertEquals(DocumentChange.Kind.REVERT, failed.getKind());
        assertEquals(found.getId(), failed.getRevertsChangeId());
        assertEquals(DocumentChange.Status.FAILED, failed.getStatus());
        assertEquals("가나대학 문서 1: AI 서버 응답 없음", failed.getError());
    }

    @Test
    @DisplayName("검사 한 번: 범위와 항목, 결과를 저장한다")
    void checkRun() {
        CheckRun run = checkRunRepository.save(CheckRun.start(CheckRun.Scope.GROUP, "가나대학 학사일정",
                "[\"INDEX_MISMATCH\"]", admin.getId()));
        run.finish("{\"items\": []}");
        flushAndClear();

        CheckRun found = checkRunRepository.findById(run.getId()).orElseThrow();
        assertEquals(CheckRun.Status.DONE, found.getStatus());
        assertEquals("가나대학 학사일정", found.getTarget());
        assertTrue(found.getItemsJson().contains("INDEX_MISMATCH"));
        assertTrue(found.getResultJson().contains("items"));
        assertNotNull(found.getFinishedAt());
    }

    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }
}

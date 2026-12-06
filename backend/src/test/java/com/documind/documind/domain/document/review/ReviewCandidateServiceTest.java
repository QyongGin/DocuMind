package com.documind.documind.domain.document.review;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentEdition;
import com.documind.documind.domain.document.DocumentOrigin;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentSource;
import com.documind.documind.domain.document.notes.NotesLedger;
import com.documind.documind.domain.document.notes.NotesLedgerRepository;
import com.documind.documind.domain.document.notes.TableNote;
import com.documind.documind.domain.document.notes.TableNoteRepository;
import com.documind.documind.global.auth.JwtProvider;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse;
import com.documind.documind.global.infra.fastapi.FastApiGroupCandidatesRequest.CatalogEntry;
import com.documind.documind.global.infra.fastapi.FastApiGroupCandidatesResponse;
import com.documind.documind.global.infra.fastapi.FastApiTableContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 검토 후보 만들기(#358): 문서 목록, 묶음 후보 모으기, 지난 판 대장 물려받기, 기호 규칙, 초안의 빈 칸만 채우기.
 * AI 서버는 모의 클라이언트다. 데이터는 지어낸 학교(가나대학)다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReviewCandidateServiceTest {

    static final String GROUP = "가나대학 장학금 안내";
    static final String INHERITED_LINE = "※ 장학금은 중복하여 받을 수 없음";
    static final String RULE_LINE = "※ 성적은 직전 학기 기준임";
    static final String HEADER = "|장학 구분|대상|금액|";

    @MockitoBean
    private FastApiClient fastApiClient;

    @Autowired
    private ReviewCandidateService candidateService;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private DocumentReviewRepository reviewRepository;

    @Autowired
    private NotesLedgerRepository ledgerRepository;

    @Autowired
    private TableNoteRepository noteRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtProvider jwtProvider;

    private User admin;
    private Document target;
    private Document last;
    private Document older;
    private Document other;

    @BeforeEach
    void setUp() {
        admin = userRepository.save(User.create("admin", "encoded-password", User.Role.ADMIN));
        last = save("2025 장학금", GROUP, 2025);
        last.applyOrigin(new DocumentOrigin(null, null, "학사공지", "2025학년도 장학금 안내", "2025학년도 장학금 안내",
                "https://ganadae.example/bbs/notice/1"));
        last = documentRepository.save(last);
        older = save("2024 장학금", GROUP, 2024);
        other = save("가나대학 학사일정", null, null);
        ledger(last.getId(), true, INHERITED_LINE, "※ 지난해에만 있던 줄");
        ledger(older.getId(), false, "※ 2024년 줄");
        target = pending("2026학년도 장학금 안내", null);
        pending("다른 대기 문서", 2026);

        when(fastApiClient.findGroupCandidates(anyLong(), anyList())).thenReturn(groupCandidates());
        when(fastApiClient.getTableContext(target.getId())).thenReturn(context());
        when(fastApiClient.getDocumentTables(last.getId())).thenReturn(new FastApiDocumentTablesResponse(last.getId(),
                List.of(new FastApiDocumentTablesResponse.Summary(1, "장학금 종류", List.of(HEADER, "|---|---|---|"))),
                null));
    }

    @AfterEach
    void tearDown() {
        reviewRepository.deleteAll();
        noteRepository.deleteAll();
        ledgerRepository.deleteAll();
        documentRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    @DisplayName("문서 목록: 검토 대기 문서는 빼고 대상은 넣으며, 같은 글 열쇠는 게시글 주소, 없으면 자기 주소다")
    void catalog_excludesWaitingAndSetsPostKey() {
        await(candidateService.start(target.getId(), "RULE").reviewId());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<CatalogEntry>> catalog = ArgumentCaptor.forClass(List.class);
        verify(fastApiClient).findGroupCandidates(eq(target.getId()), catalog.capture());
        Map<Long, CatalogEntry> entries = catalog.getValue().stream()
                .collect(java.util.stream.Collectors.toMap(CatalogEntry::documentId, entry -> entry));
        assertEquals(java.util.Set.of(target.getId(), last.getId(), older.getId(), other.getId()), entries.keySet());
        assertEquals("https://ganadae.example/bbs/notice/1", entries.get(last.getId()).postKey());
        assertEquals("2025학년도 장학금 안내", entries.get(last.getId()).title());
        assertEquals("학사공지", entries.get(last.getId()).board());
        assertEquals("https://ganadae.example/files/2024", entries.get(older.getId()).postKey());
        assertEquals("2024 장학금", entries.get(older.getId()).title());
        assertNull(entries.get(other.getId()).postKey());
    }

    @Test
    @DisplayName("묶음 후보: 구성원을 묶음 값으로 모으고, 묶음 값 없는 구성원은 새 묶음 후보 하나로, 약한 구성원을 표시한다")
    void candidates_groupMembersByGroupKey() {
        DocumentReview review = await(candidateService.start(target.getId(), "RULE").reviewId());

        ReviewCandidates candidates = ReviewCandidates.read(review.getCandidatesJson());
        assertEquals(2, candidates.group().size());
        ReviewCandidates.GroupCandidate first = candidates.group().get(0);
        assertEquals(GROUP, first.groupKey());
        assertEquals(2, first.documentCount());
        assertEquals(List.of(2024, 2025), first.years());
        assertEquals(List.of(last.getId(), older.getId()), first.members().stream()
                .map(ReviewCandidates.Member::documentId).toList());
        assertFalse(first.members().get(0).weak());
        assertTrue(first.members().get(1).weak());
        assertEquals("2025-02-12", first.members().get(0).postedAt());
        assertTrue(first.members().get(0).signals().boardFormat());
        assertNull(candidates.group().get(1).groupKey());
        assertEquals(1, candidates.group().get(1).documentCount());
        assertEquals(2026, candidates.yearChosen().year());
        assertEquals("제목 학년도", candidates.year().get(0).source());
    }

    @Test
    @DisplayName("물려받기: 고른 묶음에서 대장이 있는 가장 최근 판의 짝 표 줄을 줄 비교 글자로 맞추고, 짝 없는 표는 기호 규칙 후보다")
    void candidates_inheritLatestLedgerAndRule() {
        DocumentReview review = await(candidateService.start(target.getId(), "RULE").reviewId());

        ReviewCandidates candidates = ReviewCandidates.read(review.getCandidatesJson());
        assertEquals(new ReviewCandidates.InheritedFrom(last.getId(), 2025), candidates.notesInheritedFrom());
        assertEquals(List.of("※장학금은중복하여받을수없음"), candidates.notes().get(1).after());
        assertFalse(candidates.notes().containsKey(2));

        ReviewDraft draft = ReviewDraft.read(review.getDraftJson());
        assertEquals(GROUP, draft.groupKey());
        assertEquals(List.of(last.getId(), older.getId()), draft.memberIds());
        assertEquals(2026, draft.academicYear());
        assertTrue(draft.searchable());
        assertTrue(draft.notes().afterReviewed());
        assertTrue(draft.notes().beforeReviewed());
        assertEquals(List.of(new ReviewDraft.Line(1, "※ 장학금은  중복하여 받을 수 없음", TableNote.Source.INHERITED)),
                draft.notes().tables().get(1).after());
        assertEquals(List.of(new ReviewDraft.Line(1, "※ 일정은 바뀔 수 있음", TableNote.Source.RULE)),
                draft.notes().tables().get(2).after());
        assertEquals(DocumentReview.CandidatesStatus.READY, review.getCandidatesStatus());
        assertEquals(1, review.getDraftVersion());
    }

    @Test
    @DisplayName("관리자가 정한 칸(묶음, 학년도, 주석 없음으로 정한 표)은 후보가 덮지 않고 빈 표만 채운다")
    void candidates_doNotOverwriteDecidedFields() {
        DocumentReview open = reviewRepository.findByDocumentIdAndState(target.getId(), DocumentReview.State.OPEN)
                .orElseThrow();
        open.saveDraft("{\"groupKey\":\"가나대학 관리자 묶음\",\"academicYear\":2024,\"notes\":{\"afterReviewed\":true,"
                + "\"beforeReviewed\":false,\"tables\":{\"1\":{\"after\":[],\"before\":[]}}}}", 0);
        reviewRepository.save(open);

        DocumentReview review = await(candidateService.start(target.getId(), "RULE").reviewId());

        ReviewDraft draft = ReviewDraft.read(review.getDraftJson());
        assertEquals("가나대학 관리자 묶음", draft.groupKey());
        assertEquals(2024, draft.academicYear());
        assertEquals(List.of(), draft.notes().tables().get(1).after());
        assertFalse(draft.notes().beforeReviewed());
        assertEquals(List.of(new ReviewDraft.Line(1, "※ 일정은 바뀔 수 있음", TableNote.Source.RULE)),
                draft.notes().tables().get(2).after());
        assertNull(ReviewCandidates.read(review.getCandidatesJson()).notesInheritedFrom());
    }

    @Test
    @DisplayName("기존 문서(검토 상태 없음)는 처음 열 때 초안을 지금 DB 값과 지금 대장으로 채운다")
    void candidates_existingDocumentSeedsFromCurrentValues() {
        when(fastApiClient.getTableContext(last.getId())).thenReturn(context());
        when(fastApiClient.findGroupCandidates(anyLong(), anyList())).thenReturn(new FastApiGroupCandidatesResponse(
                String.valueOf(last.getId()), "RULE", null, List.of(), List.of(), List.of()));

        DocumentReview review = await(candidateService.start(last.getId(), "RULE").reviewId());

        ReviewDraft draft = ReviewDraft.read(review.getDraftJson());
        assertEquals(GROUP, draft.groupKey());
        assertEquals(List.of(older.getId()), draft.memberIds());
        assertEquals(2025, draft.academicYear());
        assertTrue(draft.searchable());
        assertEquals(List.of(new ReviewDraft.Line(1, "※ 장학금은  중복하여 받을 수 없음", TableNote.Source.IMPORTED)),
                draft.notes().tables().get(1).after());
        assertEquals(List.of(), draft.notes().tables().get(2).after());
    }

    @Test
    @DisplayName("기존 문서에 DB 대장이 없으면 처음 열 때 초안 주석은 기호 규칙 후보다. 색인에만 있는 대장 줄은 초안에 오지 않으므로 "
            + "그대로 반영하면 주석을 고치지 않은 표의 대장도 바뀐다(#374에서 반영을 막는 까닭)")
    void candidates_existingWithoutLedger_seedsRuleLinesOnly() {
        when(fastApiClient.getTableContext(other.getId())).thenReturn(context());
        when(fastApiClient.findGroupCandidates(anyLong(), anyList())).thenReturn(new FastApiGroupCandidatesResponse(
                String.valueOf(other.getId()), "RULE", null, List.of(), List.of(), List.of()));

        DocumentReview review = await(candidateService.start(other.getId(), "RULE").reviewId());

        ReviewDraft draft = ReviewDraft.read(review.getDraftJson());
        // 표 1의 「※ 장학금은 …」 줄(지난 대장에 있던 줄)은 기호 규칙 후보가 아니라 빠진다
        assertEquals(List.of(new ReviewDraft.Line(2, RULE_LINE, TableNote.Source.RULE)),
                draft.notes().tables().get(1).after());
        assertEquals(List.of(new ReviewDraft.Line(1, "※ 일정은 바뀔 수 있음", TableNote.Source.RULE)),
                draft.notes().tables().get(2).after());
    }

    @Test
    @DisplayName("AI 서버가 묶음 후보를 못 내면 후보 상태는 실패이고 이유를 남기며, 다시 만들 수 있다")
    void candidates_aiFailure_marksFailed() {
        when(fastApiClient.findGroupCandidates(anyLong(), anyList()))
                .thenThrow(new CustomException(ErrorCode.FASTAPI_UNAVAILABLE));

        DocumentReview review = await(candidateService.start(target.getId(), "RULE").reviewId());

        assertEquals(DocumentReview.CandidatesStatus.FAILED, review.getCandidatesStatus());
        assertEquals(ReviewCandidateService.FAILED, review.getCandidatesError());
        assertEquals(DocumentReview.CandidatesStatus.RUNNING, candidateService.start(target.getId(), "RULE")
                .candidatesStatus());
        await(review.getId());
    }

    @Test
    @DisplayName("막는 경우: 방법이 RULE이 아니면 400, 처리 중 문서는 409, 만드는 중이면 409")
    void start_rejects() {
        CustomException method = assertThrows(CustomException.class,
                () -> candidateService.start(target.getId(), "MODEL"));
        assertEquals(ErrorCode.REVIEW_INVALID, method.getErrorCode());

        Document processing = Document.create(admin, null, "f.pdf", "처리 중", 10L, "application/pdf");
        documentRepository.save(processing);
        assertEquals(ErrorCode.DOCUMENT_NOT_READY, assertThrows(CustomException.class,
                () -> candidateService.start(processing.getId(), "RULE")).getErrorCode());

        DocumentReview open = reviewRepository.findByDocumentIdAndState(target.getId(), DocumentReview.State.OPEN)
                .orElseThrow();
        open.startCandidates();
        reviewRepository.save(open);
        assertEquals(ErrorCode.CANDIDATES_RUNNING, assertThrows(CustomException.class,
                () -> candidateService.start(target.getId(), "RULE")).getErrorCode());
    }

    @Test
    @DisplayName("후보 만들기 API: 202와 검토 번호를 주고, 방법이 RULE이 아니면 400과 detail.field다. USER 권한은 403이다")
    void api_startsCandidates() throws Exception {
        String bearer = "Bearer " + jwtProvider.generateToken(admin.getUsername(), User.Role.ADMIN.name(), admin.getId());
        String path = "/api/admin/documents/" + target.getId() + "/review/candidates";

        mockMvc.perform(post(path).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"method\": \"MODEL\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("REVIEW_INVALID")))
                .andExpect(jsonPath("$.detail.field", is("method")));
        mockMvc.perform(post(path).header("Authorization", "Bearer "
                        + jwtProvider.generateToken("user", User.Role.USER.name(), 999L))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"method\": \"RULE\"}"))
                .andExpect(status().isForbidden());
        Long reviewId = reviewRepository.findByDocumentIdAndState(target.getId(), DocumentReview.State.OPEN)
                .orElseThrow().getId();
        mockMvc.perform(post(path).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"method\": \"RULE\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.reviewId", is(reviewId.intValue())))
                .andExpect(jsonPath("$.data.candidatesStatus", is("RUNNING")));
        assertEquals(DocumentReview.CandidatesStatus.READY, await(reviewId).getCandidatesStatus());
    }

    // ---- 도우미

    private Document save(String name, String groupKey, Integer academicYear) {
        Document doc = Document.create(admin, null, "f.pdf", name, 10L, "application/pdf",
                new DocumentSource(null, academicYear == null ? null : "https://ganadae.example/files/" + academicYear,
                        academicYear == null ? null : LocalDate.of(academicYear, 2, 12), academicYear), null);
        doc.applyEdition(new DocumentEdition(groupKey, false));
        doc.completeProcessing(3, 10L);
        return documentRepository.save(doc);
    }

    // 화면에서 올린 검토 대기 문서와 업로드 때 연 검토
    private Document pending(String name, Integer academicYear) {
        Document doc = Document.create(admin, null, "f.pdf", name, 10L, "application/pdf",
                new DocumentSource(null, null, null, academicYear), null);
        doc.markPendingReview();
        doc.completeProcessing(3, 10L);
        doc = documentRepository.save(doc);
        reviewRepository.save(DocumentReview.open(doc.getId(), DocumentReview.Method.RULE));
        return doc;
    }

    private void ledger(Long documentId, boolean beforeReviewed, String... afterLines) {
        ledgerRepository.save(NotesLedger.of(documentId, true, beforeReviewed, NotesLedger.Origin.IMPORTED, null));
        for (int i = 0; i < afterLines.length; i++) {
            noteRepository.save(TableNote.of(documentId, 1, TableNote.Side.AFTER, i, afterLines[i],
                    TableNote.Source.IMPORTED));
        }
    }

    private FastApiGroupCandidatesResponse groupCandidates() {
        FastApiGroupCandidatesResponse.Signals all = new FastApiGroupCandidatesResponse.Signals(true, true, true, true);
        FastApiGroupCandidatesResponse.Signals header = new FastApiGroupCandidatesResponse.Signals(false, true, false,
                false);
        return new FastApiGroupCandidatesResponse(String.valueOf(target.getId()), "RULE",
                new FastApiGroupCandidatesResponse.YearChoice(2026, "제목 학년도"),
                List.of(new FastApiGroupCandidatesResponse.YearCandidate(2026, "제목 학년도", "2026학년도 장학금 안내")),
                List.of(new FastApiGroupCandidatesResponse.Member(String.valueOf(last.getId()), "2025 장학금", 2025, GROUP,
                                all, true, false, Map.of("title", "장학금안내")),
                        new FastApiGroupCandidatesResponse.Member(String.valueOf(older.getId()), "2024 장학금", 2024,
                                GROUP, header, true, false, Map.of()),
                        new FastApiGroupCandidatesResponse.Member(String.valueOf(other.getId()), "가나대학 학사일정", null,
                                null, header, false, true, Map.of())),
                List.of(new FastApiGroupCandidatesResponse.Weak(String.valueOf(older.getId()), "weak", 0.2,
                        String.valueOf(last.getId()))));
    }

    /**
     * 대상 문서의 표 둘: 표 1은 지난 판 표 1과 머리가 같고(줄 사이 공백이 다른 물려받을 줄 하나), 표 2는 짝이 없고
     * 기호 규칙 후보 줄과 후보가 아닌 줄이 하나씩이다.
     *
     * @return table-context 응답
     */
    static List<FastApiTableContext> context() {
        return List.of(
                new FastApiTableContext(1, "장학금 종류", List.of(HEADER, "|---|---|---|"), 6,
                        List.of(HEADER, "|---|---|---|"),
                        List.of(new FastApiTableContext.Line(1, "가. 교내 장학금", "가.교내장학금", false, null)),
                        List.of(new FastApiTableContext.Line(1, "※ 장학금은  중복하여 받을 수 없음", "※장학금은중복하여받을수없음",
                                        false, null),
                                new FastApiTableContext.Line(2, RULE_LINE, "※성적은직전학기기준임", true, "symbol_rule"),
                                new FastApiTableContext.Line(3, "나. 교외 장학금", "나.교외장학금", false, null)),
                        new FastApiTableContext.Repeats(Map.of(), Map.of("2", 2))),
                new FastApiTableContext(2, "신청 일정", List.of("|구분|일정|", "|---|---|"), 3,
                        List.of("|구분|일정|", "|---|---|"), List.of(),
                        List.of(new FastApiTableContext.Line(1, "※ 일정은 바뀔 수 있음", "※일정은바뀔수있음", true,
                                        "symbol_rule"),
                                new FastApiTableContext.Line(2, "나. 신청 방법", "나.신청방법", false, null)),
                        null));
    }

    // 후보 만들기가 끝날 때까지 기다린다(5초)
    private DocumentReview await(Long reviewId) {
        for (int i = 0; i < 100; i++) {
            DocumentReview review = reviewRepository.findById(reviewId).orElseThrow();
            if (review.getCandidatesStatus() != DocumentReview.CandidatesStatus.RUNNING) {
                return review;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return fail("후보 만들기가 끝나지 않았습니다. reviewId=" + reviewId);
    }
}

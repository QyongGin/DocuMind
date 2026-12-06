package com.documind.documind.domain.document.review;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.change.ChangeCommand;
import com.documind.documind.domain.document.change.ChangePreview;
import com.documind.documind.domain.document.change.ChangePreviewService;
import com.documind.documind.domain.document.change.ChangeResult;
import com.documind.documind.domain.document.change.ChangeTarget;
import com.documind.documind.domain.document.change.DocumentChange;
import com.documind.documind.domain.document.change.DocumentChangeItem.Field;
import com.documind.documind.domain.document.change.DocumentChangeItemRepository;
import com.documind.documind.domain.document.change.DocumentChangeService;
import com.documind.documind.domain.document.change.IndexLedgerGuard;
import com.documind.documind.domain.document.change.LedgerSnapshot;
import com.documind.documind.domain.document.change.OriginalFiles;
import com.documind.documind.domain.document.notes.LineKey;
import com.documind.documind.domain.document.notes.NotesLedgerRepository;
import com.documind.documind.domain.document.notes.TableNote;
import com.documind.documind.domain.document.notes.TableNoteRepository;
import com.documind.documind.domain.document.review.DocumentReviewResponse.CandidatesView;
import com.documind.documind.domain.document.review.DocumentReviewResponse.CurrentView;
import com.documind.documind.domain.document.review.DocumentReviewResponse.DocumentView;
import com.documind.documind.domain.document.review.DocumentReviewResponse.DraftView;
import com.documind.documind.domain.document.review.DocumentReviewResponse.Editable;
import com.documind.documind.domain.document.review.DocumentReviewResponse.LineView;
import com.documind.documind.domain.document.review.DocumentReviewResponse.NotesView;
import com.documind.documind.domain.document.review.DocumentReviewResponse.ReviewView;
import com.documind.documind.domain.document.review.DocumentReviewResponse.TableRef;
import com.documind.documind.domain.document.review.DocumentReviewResponse.TableView;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiTableContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 문서 검토 API의 일(#358): 검토 조회, 초안 저장과 결정, 반영, 지난 판 대장 받기.
 *
 * <p>반영은 초안을 문서마다 목표 값으로 바꿔 반영 엔진({@link DocumentChangeService#apply})에 넘긴다. 방법 고르기, 원본 없는
 * 다시 색인 막기(409), 실패 처리는 엔진이 한다. 「승인됨」과 검토 닫기는 색인이 모두 성공한 뒤 엔진이 쓴다.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentReviewService {

    static final String TABLES_ERROR = "표를 읽지 못했어요. 잠시 뒤 다시 열어 주세요.";
    private static final int MAX_GROUP_KEY_LENGTH = 200;
    private static final int MIN_YEAR = 1990;
    private static final int MAX_YEAR = 2100;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final ReviewDocumentRepository documentRepository;
    private final DocumentReviewRepository reviewRepository;
    private final NotesLedgerRepository ledgerRepository;
    private final TableNoteRepository noteRepository;
    private final DocumentChangeItemRepository changeItemRepository;
    private final FastApiClient fastApiClient;
    private final NotesInheritance inheritance;
    private final ReviewCandidateService candidateService;
    private final DocumentChangeService changeService;
    private final ChangePreviewService previewService;
    private final OriginalFiles originalFiles;
    private final IndexLedgerGuard ledgerGuard;
    private final TransactionTemplate transactionTemplate;

    /**
     * 검토 화면 전체를 읽는다. 표는 매번 AI 서버에서 읽고, 읽지 못하면 표 없이 문구만 싣는다.
     *
     * @param documentId 문서 번호
     * @return 검토 화면
     * @throws CustomException 문서가 없으면 DOCUMENT_NOT_FOUND
     */
    public DocumentReviewResponse find(Long documentId) {
        Snapshot snapshot = transactionTemplate.execute(status -> snapshot(documentId, false));
        Context context = context(documentId);
        return view(snapshot, context);
    }

    /**
     * 초안을 저장하고 결정을 기록한다. 열린 검토가 없으면 연다. 승인 안 함이면 검토를 닫고 문서를 승인 안 함으로 둔다
     * (색인은 그대로 검색 제외라 반영이 필요 없다).
     *
     * @param documentId 문서 번호
     * @param request    초안과 결정
     * @param userId     결정한 관리자(users.id)
     * @return 저장한 뒤의 검토 화면
     * @throws CustomException 값이 틀리면 REVIEW_INVALID({@code detail.field}), 문서가 없으면 DOCUMENT_NOT_FOUND,
     *                         판 번호가 다르면 REVIEW_DRAFT_STALE, 반영 중이면 CHANGE_IN_PROGRESS, 원본이 없는 문서에서
     *                         주석이 지금 대장과 달라지면 ORIGINAL_FILE_MISSING
     */
    public DocumentReviewResponse save(Long documentId, ReviewDraftRequest request, Long userId) {
        String groupKey = validate(request);
        // 주석을 정하면 줄 번호를 글자로 바꿔야 하므로 표를 꼭 읽는다. 아니면 읽지 못해도 저장한다
        Context context = request.notes() == null ? context(documentId)
                : new Context(fastApiClient.getTableContext(documentId), null);
        transactionTemplate.executeWithoutResult(status -> {
            Document document = documentRepository.lockActive(documentId)
                    .orElseThrow(() -> new CustomException(ErrorCode.DOCUMENT_NOT_FOUND));
            if (!changeItemRepository.findDocumentIdsInChanges(List.of(documentId), DocumentChange.Status.APPLYING)
                    .isEmpty()) {
                throw new CustomException(ErrorCode.CHANGE_IN_PROGRESS);
            }
            List<Long> memberIds = members(request.memberIds(), documentId);
            DocumentReview review = candidateService.openReview(document);
            ReviewCandidates candidates = ReviewCandidates.read(review.getCandidatesJson());
            ReviewDraft draft = new ReviewDraft(groupKey, memberIds, request.academicYear(),
                    Boolean.TRUE.equals(request.yearPrimary()), !Boolean.FALSE.equals(request.searchable()),
                    notes(request.notes(), context.tables(), candidates));
            // 원본이 없으면 주석을 바꾼 초안은 반영할 수 없으므로 저장 때 막는다(묶음과 학년도만 바꾸는 저장은 된다)
            if (draft.notes() != null && notesChanged(documentId, draft.notes())
                    && originalFiles.find(document).isEmpty()) {
                throw new CustomException(ErrorCode.ORIGINAL_FILE_MISSING,
                        "원본이 서버에 없어 주석을 바꿀 수 없어요. 묶음과 학년도만 바꿀 수 있어요.");
            }
            review.saveDraft(draft.toJson(), request.draftVersion());
            decide(review, document, request.decision(), userId);
        });
        return view(transactionTemplate.execute(status -> snapshot(documentId, true)), context);
    }

    /**
     * 승인한 검토를 반영한다. 초안을 이 문서와 같은 묶음으로 옮길 문서, 끌 대표 문서의 목표 값으로 바꿔 반영 엔진에 넘긴다.
     *
     * @param documentId 문서 번호
     * @param userId     반영한 관리자(users.id)
     * @return 반영 번호, 상태, 방법
     * @throws CustomException 문서가 없으면 DOCUMENT_NOT_FOUND, 승인한 열린 검토가 없으면 REVIEW_NOT_DECIDED, 다시 색인할 문서에
     *                         원본이 없으면 ORIGINAL_FILE_MISSING(원본 없는 문서의 주석 변경), 반영 중이면 CHANGE_IN_PROGRESS,
     *                         DB에 주석 대장이 없고 색인에만 대장 표시가 있는 문서의 주석 반영은 DOCUMENT_NOT_READY
     *                         ({@code detail.reason} NOTES_LEDGER_NOT_IMPORTED). 다시 색인하면 주석을 고치지 않은 표의
     *                         대장까지 초안 값(물려받은 줄이나 기호 규칙 후보)으로 바뀌므로 대장 넣기를 먼저 해야 한다
     */
    public ChangeResult apply(Long documentId, Long userId) {
        ChangeCommand command = transactionTemplate.execute(status -> command(documentId, userId));
        boolean notes = command.targets().stream()
                .anyMatch(target -> target.documentId().equals(documentId) && target.has(Field.NOTES_LEDGER));
        if (notes && ledgerGuard.indexOnly(documentId)) {
            throw new CustomException(ErrorCode.DOCUMENT_NOT_READY,
                    "색인에 있는 주석 대장을 DB에 넣은 뒤에 주석을 반영할 수 있어요.",
                    Map.of("reason", IndexLedgerGuard.NOTES_LEDGER_NOT_IMPORTED));
        }
        ChangePreview preview = previewService.preview(command.targets());
        return changeService.apply(command.withPreview(preview.toJson()));
    }

    /**
     * 지금 초안을 반영하면 해 탭이 어떻게 되는지 센다(7번). 결정 전에도 된다. DB는 바꾸지 않는다.
     *
     * @param documentId 문서 번호
     * @return 미리 보기(6-7절 모양)
     * @throws CustomException 문서가 없으면 DOCUMENT_NOT_FOUND, 열린 검토나 초안이 없으면 REVIEW_NOT_FOUND
     */
    public ChangePreview preview(Long documentId) {
        List<ChangeTarget> targets = transactionTemplate.execute(status -> {
            documentRepository.findActive(documentId)
                    .orElseThrow(() -> new CustomException(ErrorCode.DOCUMENT_NOT_FOUND));
            DocumentReview review = reviewRepository.findByDocumentIdAndState(documentId, DocumentReview.State.OPEN)
                    .filter(found -> found.getDraftJson() != null)
                    .orElseThrow(() -> new CustomException(ErrorCode.REVIEW_NOT_FOUND));
            return targets(documentId, ReviewDraft.read(review.getDraftJson()));
        });
        return previewService.preview(targets);
    }

    /**
     * 지난 판 대장을 이 문서의 표에 맞춰 고를 줄 번호로 돌려준다. 저장하지 않는다(화면이 초안에 넣는다).
     *
     * @param documentId     문서 번호
     * @param fromDocumentId 지난 판 문서
     * @return 표마다 고를 줄 번호와 못 맞춘 수
     * @throws CustomException 문서가 없으면 DOCUMENT_NOT_FOUND, 지난 판에 대장이 없거나 자기 자신이면 REVIEW_INVALID
     */
    public InheritResponse inherit(Long documentId, Long fromDocumentId) {
        documentRepository.findActive(documentId).orElseThrow(() -> new CustomException(ErrorCode.DOCUMENT_NOT_FOUND));
        if (documentId.equals(fromDocumentId)) {
            throw new CustomException(ErrorCode.REVIEW_INVALID, "다른 문서의 대장만 받을 수 있어요.",
                    Map.of("field", "fromDocumentId"));
        }
        NotesInheritance.Result result = inheritance.inherit(fromDocumentId, fastApiClient.getTableContext(documentId));
        return new InheritResponse(result.fromDocumentId(), result.fromAcademicYear(), result.tables().stream()
                .map(table -> new InheritResponse.Table(table.tableNumber(), table.fromTableNumber(),
                        table.after().stream().map(FastApiTableContext.Line::n).toList(),
                        table.before().stream().map(FastApiTableContext.Line::n).toList(), table.unmatchedLines()))
                .toList(), result.unmatchedTables());
    }

    // ---- 초안 저장

    // 묶음 이름, 학년도 범위, 대표 문서 조건. 정리한 묶음 값을 돌려준다
    private static String validate(ReviewDraftRequest request) {
        String groupKey = request.groupKey() == null || request.groupKey().isBlank() ? null : request.groupKey().trim();
        if (groupKey != null && groupKey.length() > MAX_GROUP_KEY_LENGTH) {
            throw invalid("groupKey", "묶음 이름은 200자까지예요.");
        }
        Integer year = request.academicYear();
        if (year != null && (year < MIN_YEAR || year > MAX_YEAR)) {
            throw invalid("academicYear", "학년도는 1990~2100이어야 해요.");
        }
        if (Boolean.TRUE.equals(request.yearPrimary()) && (groupKey == null || year == null)) {
            throw invalid("yearPrimary", "묶음과 학년도가 있어야 대표 문서로 고를 수 있어요.");
        }
        return groupKey;
    }

    // 같은 묶음에 넣을 문서: 살아 있고 검토 대기나 승인 안 함이 아닌 다른 문서
    private List<Long> members(List<Long> requested, Long documentId) {
        if (requested == null) {
            return List.of();
        }
        List<Long> ids = requested.stream().distinct().toList();
        for (Long id : ids) {
            boolean usable = id != null && !id.equals(documentId) && documentRepository.findActive(id)
                    .filter(member -> member.getReviewStatus() != DocumentReviewStatus.PENDING
                            && member.getReviewStatus() != DocumentReviewStatus.REJECTED).isPresent();
            if (!usable) {
                throw invalid("memberIds", "같은 묶음에 넣을 수 없는 문서가 있어요. 문서 " + id);
            }
        }
        return ids;
    }

    // 줄 번호를 table-context의 글자로 바꾼다. 출처는 물려받은 줄, 기호 규칙 후보, 관리자가 고른 줄 차례로 정한다
    private static ReviewDraft.Notes notes(ReviewDraftRequest.NotesRequest request, List<FastApiTableContext> context,
                                           ReviewCandidates candidates) {
        if (request == null) {
            return null;
        }
        Map<Integer, ReviewDraft.Table> tables = new TreeMap<>();
        Map<String, ReviewDraftRequest.TableRequest> requested = request.tables() == null ? Map.of() : request.tables();
        for (Map.Entry<String, ReviewDraftRequest.TableRequest> entry : requested.entrySet()) {
            int number = tableNumber(entry.getKey());
            FastApiTableContext table = context.stream().filter(found -> found.tableNumber() == number).findFirst()
                    .orElseThrow(() -> invalid("notes.tables", "없는 표예요. 표 " + entry.getKey()));
            ReviewCandidates.InheritedTable inherited = candidates == null ? null : candidates.notes().get(number);
            ReviewDraftRequest.TableRequest picked = entry.getValue();
            if (tables.containsKey(number)) {
                throw invalid("notes.tables", "같은 표가 두 번 있어요. 표 " + entry.getKey());
            }
            tables.put(number, new ReviewDraft.Table(
                    lines(picked == null ? null : picked.after(), table, TableNote.Side.AFTER, inherited),
                    lines(picked == null ? null : picked.before(), table, TableNote.Side.BEFORE, inherited)));
        }
        return new ReviewDraft.Notes(request.afterReviewed(), request.beforeReviewed(), tables);
    }

    private static List<ReviewDraft.Line> lines(List<Integer> numbers, FastApiTableContext table, TableNote.Side side,
                                                ReviewCandidates.InheritedTable inherited) {
        if (numbers == null) {
            return List.of();
        }
        List<FastApiTableContext.Line> available = ReviewDrafts.lines(table, side);
        Set<String> inheritedKeys = inherited == null ? Set.of()
                : new HashSet<>(side == TableNote.Side.AFTER ? inherited.after() : inherited.before());
        List<ReviewDraft.Line> lines = new ArrayList<>();
        for (Integer n : numbers.stream().distinct().sorted().toList()) {
            FastApiTableContext.Line line = available.stream().filter(found -> n != null && found.n() == n).findFirst()
                    .orElseThrow(() -> invalid("notes.tables", "표 " + table.tableNumber() + "에 없는 줄이에요. 줄 " + n));
            TableNote.Source source = inheritedKeys.contains(line.key()) ? TableNote.Source.INHERITED
                    : line.candidate() ? TableNote.Source.RULE : TableNote.Source.ADMIN;
            lines.add(new ReviewDraft.Line(line.n(), line.text(), source));
        }
        return lines;
    }

    private static int tableNumber(String key) {
        try {
            return Integer.parseInt(key.trim());
        } catch (NumberFormatException e) {
            throw invalid("notes.tables", "표 번호는 정수여야 해요. 표 " + key);
        }
    }

    private static void decide(DocumentReview review, Document document, ReviewDraftRequest.Decision decision,
                               Long userId) {
        switch (decision) {
            case DRAFT -> review.clearDecision();
            case APPROVE -> review.decide(DocumentReview.Decision.APPROVE, userId);
            case REJECT -> {
                document.rejectReview();
                review.decide(DocumentReview.Decision.REJECT, userId);
                review.close(null);
            }
        }
    }

    // ---- 반영

    private ChangeCommand command(Long documentId, Long userId) {
        documentRepository.findActive(documentId)
                .orElseThrow(() -> new CustomException(ErrorCode.DOCUMENT_NOT_FOUND));
        DocumentReview review = reviewRepository.findByDocumentIdAndState(documentId, DocumentReview.State.OPEN)
                .filter(found -> found.getDecision() == DocumentReview.Decision.APPROVE)
                .orElseThrow(() -> new CustomException(ErrorCode.REVIEW_NOT_DECIDED));
        List<ChangeTarget> targets = targets(documentId, ReviewDraft.read(review.getDraftJson()));
        log.info("검토 반영 요청. documentId={} reviewId={} targets={}", documentId, review.getId(),
                targets.stream().map(ChangeTarget::documentId).toList());
        return ChangeCommand.of(DocumentChange.Kind.REVIEW, review.getDraftJson(), userId, targets)
                .withReview(review.getId());
    }

    // 초안을 문서마다 목표 값으로: 이 문서(승인), 같은 묶음으로 옮길 문서, 끌 같은 해의 다른 대표. 반영과 미리 보기가 함께 쓴다
    private List<ChangeTarget> targets(Long documentId, ReviewDraft draft) {
        boolean primary = Boolean.TRUE.equals(draft.yearPrimary());

        Map<Long, ChangeTarget> targets = new LinkedHashMap<>();
        ChangeTarget self = ChangeTarget.of(documentId).groupKey(draft.groupKey()).academicYear(draft.academicYear())
                .yearPrimary(primary).searchExcluded(Boolean.FALSE.equals(draft.searchable()))
                .reviewStatus(DocumentReviewStatus.APPROVED);
        targets.put(documentId, draft.notes() == null ? self : self.notesLedger(ReviewDrafts.ledgerOf(draft.notes())));
        if (draft.groupKey() != null && draft.memberIds() != null) {
            for (Long memberId : draft.memberIds()) {
                documentRepository.findActive(memberId)
                        .filter(member -> !draft.groupKey().equals(member.getGroupKey()))
                        .ifPresent(member -> targets.put(memberId, ChangeTarget.of(memberId).groupKey(draft.groupKey())));
            }
        }
        if (primary) {
            documentRepository.findPrimaries(draft.groupKey(), draft.academicYear()).stream()
                    .map(Document::getId).filter(id -> !id.equals(documentId))
                    .forEach(id -> targets.merge(id, ChangeTarget.of(id).yearPrimary(false),
                            (kept, added) -> kept.yearPrimary(false)));
        }
        return List.copyOf(targets.values());
    }

    // 초안 주석이 지금 대장과 색인에 들어갈 내용(확인 표시와 줄 글자)이 다른지. 반영 엔진과 같은 기준이다(출처만 다른 것은 같은
    // 주석이라 다시 색인하지 않는다)
    private boolean notesChanged(Long documentId, ReviewDraft.Notes notes) {
        String current = ledgerRepository.findById(documentId).map(found -> LedgerSnapshot.read(found,
                        noteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(documentId)))
                .map(LedgerSnapshot::toIndexJson).orElse(null);
        return !ReviewDrafts.ledgerOf(notes).toIndexJson().equals(current);
    }

    // ---- 화면 만들기

    // DB 값을 한 번에 읽는다. 저장 직후에는 닫힌 검토(승인 안 함)도 보여 준다
    private Snapshot snapshot(Long documentId, boolean latestReview) {
        Document document = documentRepository.findActive(documentId)
                .orElseThrow(() -> new CustomException(ErrorCode.DOCUMENT_NOT_FOUND));
        Optional<DocumentReview> review = reviewRepository.findByDocumentIdAndState(documentId,
                DocumentReview.State.OPEN);
        if (review.isEmpty() && latestReview) {
            review = reviewRepository.findFirstByDocumentIdOrderByIdDesc(documentId);
        }
        LedgerSnapshot ledger = ledgerRepository.findById(documentId).map(found -> LedgerSnapshot.read(found,
                noteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(documentId))).orElse(null);
        return new Snapshot(document, review.orElse(null), ledger, originalFiles.find(document).isPresent());
    }

    private Context context(Long documentId) {
        try {
            return new Context(fastApiClient.getTableContext(documentId), null);
        } catch (RuntimeException e) {
            log.warn("검토 화면의 표를 읽지 못했습니다. documentId={}", documentId, e);
            return new Context(null, TABLES_ERROR);
        }
    }

    private static DocumentReviewResponse view(Snapshot snapshot, Context context) {
        Document document = snapshot.document();
        DocumentView documentView = new DocumentView(document.getId(), document.getOriginalName(),
                document.getReviewStatus(), document.getProcessingStatus(), document.hasStoredFile(),
                document.isSearchExcluded(), document.getOriginTitle(),
                document.getSourcePostedAt() == null ? null : document.getSourcePostedAt().toString());
        CurrentView current = new CurrentView(document.getGroupKey(), document.getAcademicYear(),
                document.isYearPrimary(), document.isSearchExcluded(),
                snapshot.ledger() == null ? null : readMap(snapshot.ledger().toIndexJson()));
        DocumentReview review = snapshot.review();
        ReviewCandidates candidates = review == null ? null : ReviewCandidates.read(review.getCandidatesJson());
        List<TableView> tables = context.tables() == null ? List.of() : context.tables().stream()
                .map(table -> table(table, candidates, snapshot.ledger())).toList();
        Editable editable = snapshot.originalStored() ? new Editable(true, null)
                : new Editable(false, ErrorCode.ORIGINAL_FILE_MISSING.name());
        return new DocumentReviewResponse(documentView, current,
                review == null ? null : review(review, candidates, context.tables()), tables, context.error(), editable);
    }

    private static ReviewView review(DocumentReview review, ReviewCandidates candidates,
                                     List<FastApiTableContext> context) {
        ReviewDraft draft = ReviewDraft.read(review.getDraftJson());
        DraftView draftView = new DraftView(draft.groupKey(), draft.memberIds() == null ? List.of() : draft.memberIds(),
                draft.academicYear(), Boolean.TRUE.equals(draft.yearPrimary()),
                !Boolean.FALSE.equals(draft.searchable()),
                draft.notes() == null ? null : new NotesView(draft.notes().afterReviewed(),
                        draft.notes().beforeReviewed(), ReviewDrafts.numbers(draft.notes(), context)));
        CandidatesView candidatesView = candidates == null ? null : new CandidatesView(candidates.group(),
                candidates.yearChosen(), candidates.year(), candidates.notesInheritedFrom());
        return new ReviewView(review.getId(), review.getState(), review.getDecision(), review.getMethod(),
                review.getDraftVersion(), review.getCandidatesStatus(), review.getCandidatesError(), candidatesView,
                draftView);
    }

    private static TableView table(FastApiTableContext table, ReviewCandidates candidates, LedgerSnapshot ledger) {
        ReviewCandidates.InheritedTable inherited = candidates == null ? null : candidates.notes()
                .get(table.tableNumber());
        return new TableView(table.tableNumber(), table.title(), table.rowsTotal(),
                table.header() == null ? List.of() : table.header(),
                table.headRows() == null ? List.of() : table.headRows(),
                lineViews(table, TableNote.Side.BEFORE, inherited, ledger),
                lineViews(table, TableNote.Side.AFTER, inherited, ledger),
                inherited == null ? null : new TableRef(inherited.fromDocumentId(), inherited.fromTableNumber()));
    }

    // 물려받은 줄이 이기고(INHERITED), 아니면 AI 서버의 기호 규칙 후보(RULE)다. 표 앞 줄에는 기호 규칙 후보가 없다
    private static List<LineView> lineViews(FastApiTableContext table, TableNote.Side side,
                                            ReviewCandidates.InheritedTable inherited, LedgerSnapshot ledger) {
        Set<String> inheritedKeys = inherited == null ? Set.of()
                : new HashSet<>(side == TableNote.Side.AFTER ? inherited.after() : inherited.before());
        Set<String> currentKeys = ledger == null ? Set.of() : ledger.lines().stream()
                .filter(line -> line.tableNumber() == table.tableNumber() && line.side() == side)
                .map(line -> LineKey.of(line.text())).collect(Collectors.toSet());
        Map<String, Integer> repeats = table.repeats() == null ? null
                : side == TableNote.Side.AFTER ? table.repeats().after() : table.repeats().before();
        return ReviewDrafts.lines(table, side).stream().map(line -> {
            boolean inheritedLine = inheritedKeys.contains(line.key());
            boolean rule = side == TableNote.Side.AFTER && line.candidate();
            String source = inheritedLine ? TableNote.Source.INHERITED.name() : rule ? TableNote.Source.RULE.name() : null;
            return new LineView(line.n(), line.text(), line.key(),
                    repeats == null ? 0 : repeats.getOrDefault(String.valueOf(line.n()), 0),
                    source != null, source, currentKeys.contains(line.key()));
        }).toList();
    }

    private static Map<String, Object> readMap(String json) {
        try {
            return JSON.readValue(json, new TypeReference<>() {
            });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("주석 대장 JSON을 읽지 못했습니다.", e);
        }
    }

    private static CustomException invalid(String field, String message) {
        return new CustomException(ErrorCode.REVIEW_INVALID, message, Map.of("field", field));
    }

    // 화면을 만들 DB 값
    private record Snapshot(Document document, DocumentReview review, LedgerSnapshot ledger, boolean originalStored) {
    }

    // table-context와 읽지 못했을 때 문구
    private record Context(List<FastApiTableContext> tables, String error) {
    }

    /**
     * 지난 판 대장 받기 응답(#358).
     *
     * @param fromDocumentId   지난 판 문서
     * @param fromAcademicYear 지난 판 학년도
     * @param tables           짝을 찾은 표마다 고를 줄 번호
     * @param unmatchedTables  이 문서 표 가운데 지난 판에서 짝을 찾지 못한 표 번호
     */
    public record InheritResponse(Long fromDocumentId, Integer fromAcademicYear, List<Table> tables,
                                  List<Integer> unmatchedTables) {

        /**
         * 표 하나.
         *
         * @param tableNumber     이 문서 표 번호
         * @param fromTableNumber 지난 판 짝 표 번호
         * @param after           고를 주석 줄 번호
         * @param before          고를 범례 줄 번호
         * @param unmatchedLines  지난 판 대장 줄 가운데 이 문서 원문에서 찾지 못한 수
         */
        public record Table(int tableNumber, int fromTableNumber, List<Integer> after, List<Integer> before,
                            int unmatchedLines) {
        }
    }
}

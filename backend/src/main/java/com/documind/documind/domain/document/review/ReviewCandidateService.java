package com.documind.documind.domain.document.review;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentProcessingStatus;
import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.change.LedgerSnapshot;
import com.documind.documind.domain.document.notes.NotesLedgerRepository;
import com.documind.documind.domain.document.notes.TableNote;
import com.documind.documind.domain.document.notes.TableNoteRepository;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiGroupCandidatesRequest.CatalogEntry;
import com.documind.documind.global.infra.fastapi.FastApiGroupCandidatesResponse;
import com.documind.documind.global.infra.fastapi.FastApiTableContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 검토 후보 만들기(#358). 규칙만으로 후보를 낸다: AI 서버의 묶음 후보와 학년도 후보, 표 앞뒤 줄의 기호 규칙, 고른 묶음의
 * 지난 판 대장 물려받기. 모델을 부르지 않는다.
 *
 * <p>순서: ① 문서 목록(catalog)을 만들어 AI 서버 묶음 후보를 받는다 ② 표 앞뒤 줄(table-context)을 읽는다 ③ 고른 묶음에서
 * 대장이 있는 문서 가운데 학년도가 가장 큰 문서의 대장을 물려받는다 ④ 물려받지 못한 표는 AI 서버의 기호 규칙 후보를 쓴다
 * ⑤ 후보를 저장하고 초안의 빈 칸만 후보 첫째로 채운다. 관리자가 정한 칸은 덮지 않는다.</p>
 *
 * <p>AI 서버 호출은 업로드, 반영과 같은 문서 처리 실행기에서 한다(AI 서버를 겹쳐 쓰지 않게).</p>
 */
@Slf4j
@Service
public class ReviewCandidateService {

    static final String FAILED = "추천을 만들지 못했어요. 다시 만들어 주세요.";
    static final String QUEUE_FULL = "기다리는 일이 많아 추천을 시작하지 못했어요. 잠시 뒤 다시 만들어 주세요.";

    private final ReviewDocumentRepository documentRepository;
    private final DocumentReviewRepository reviewRepository;
    private final NotesLedgerRepository ledgerRepository;
    private final TableNoteRepository noteRepository;
    private final FastApiClient fastApiClient;
    private final NotesInheritance inheritance;
    private final TransactionTemplate transactionTemplate;
    private final Executor executor;

    /**
     * @param documentRepository  문서 조회
     * @param reviewRepository    검토
     * @param ledgerRepository    반영된 대장
     * @param noteRepository      반영된 대장 줄
     * @param fastApiClient       AI 서버
     * @param inheritance         지난 판 대장 물려받기
     * @param transactionTemplate 단계마다 트랜잭션
     * @param executor            문서 처리 실행기
     */
    public ReviewCandidateService(ReviewDocumentRepository documentRepository, DocumentReviewRepository reviewRepository,
                                  NotesLedgerRepository ledgerRepository, TableNoteRepository noteRepository,
                                  FastApiClient fastApiClient, NotesInheritance inheritance,
                                  TransactionTemplate transactionTemplate,
                                  @Qualifier("documentProcessingExecutor") Executor executor) {
        this.documentRepository = documentRepository;
        this.reviewRepository = reviewRepository;
        this.ledgerRepository = ledgerRepository;
        this.noteRepository = noteRepository;
        this.fastApiClient = fastApiClient;
        this.inheritance = inheritance;
        this.transactionTemplate = transactionTemplate;
        this.executor = executor;
    }

    /**
     * 후보 만들기를 시작한다. 열린 검토가 없으면 연다. 후보는 뒤에서 만들고, 검토 조회의 {@code candidatesStatus}로 끝남을 안다.
     *
     * @param documentId 문서 번호
     * @param method     후보를 낼 방법(지금은 RULE만)
     * @return 검토 번호와 후보 만들기 상태
     * @throws CustomException 방법이 틀리면 REVIEW_INVALID, 문서가 없으면 DOCUMENT_NOT_FOUND, 처리 중이거나 실패한 문서면
     *                         DOCUMENT_NOT_READY, 이미 만드는 중이면 CANDIDATES_RUNNING
     */
    public Started start(Long documentId, String method) {
        if (!DocumentReview.Method.RULE.name().equals(method)) {
            throw new CustomException(ErrorCode.REVIEW_INVALID, "후보는 지금 RULE 방법만 만들 수 있어요.",
                    Map.of("field", "method"));
        }
        Long reviewId = transactionTemplate.execute(status -> {
            Document document = documentRepository.lockActive(documentId)
                    .orElseThrow(() -> new CustomException(ErrorCode.DOCUMENT_NOT_FOUND));
            if (document.getProcessingStatus() != DocumentProcessingStatus.READY) {
                throw new CustomException(ErrorCode.DOCUMENT_NOT_READY);
            }
            DocumentReview review = openReview(document);
            if (review.getCandidatesStatus() == DocumentReview.CandidatesStatus.RUNNING) {
                throw new CustomException(ErrorCode.CANDIDATES_RUNNING);
            }
            review.startCandidates();
            return reviewRepository.save(review).getId();
        });
        try {
            executor.execute(() -> run(documentId, reviewId));
        } catch (RejectedExecutionException e) {
            log.warn("후보 만들기를 시작하지 못했습니다. documentId={}", documentId, e);
            fail(reviewId, QUEUE_FULL);
        }
        return new Started(reviewId, DocumentReview.CandidatesStatus.RUNNING);
    }

    /**
     * 문서의 열린 검토를 찾고, 없으면 연다. 승인 안 함 문서는 검토를 다시 열면 검토 대기가 된다. 부르는 쪽 트랜잭션 안에서 돈다.
     *
     * @param document 문서(잠근 것)
     * @return 열린 검토
     */
    DocumentReview openReview(Document document) {
        return reviewRepository.findByDocumentIdAndState(document.getId(), DocumentReview.State.OPEN)
                .orElseGet(() -> {
                    if (document.getReviewStatus() == DocumentReviewStatus.REJECTED) {
                        document.reopenReview();
                    }
                    return reviewRepository.save(DocumentReview.open(document.getId(), DocumentReview.Method.RULE));
                });
    }

    // ---- 뒤에서 하는 일

    private void run(Long documentId, Long reviewId) {
        try {
            Catalog catalog = transactionTemplate.execute(status -> catalog(documentId));
            FastApiGroupCandidatesResponse found = fastApiClient.findGroupCandidates(documentId, catalog.entries());
            List<FastApiTableContext> context = tableContext(documentId);
            Plan plan = transactionTemplate.execute(status -> plan(documentId, reviewId, found, catalog, context));
            NotesInheritance.Result inherited = inherit(plan.sourceId(), context);
            transactionTemplate.executeWithoutResult(status -> save(documentId, reviewId, plan, context, inherited));
        } catch (RuntimeException e) {
            log.warn("후보 만들기 실패. documentId={} reviewId={}", documentId, reviewId, e);
            fail(reviewId, FAILED);
        }
    }

    // ① 살아 있고 검토 대기나 승인 안 함이 아닌 문서 전부 + 대상 문서
    private Catalog catalog(Long documentId) {
        Map<Long, Document> documents = documentRepository.findAllActive().stream()
                .collect(Collectors.toMap(Document::getId, Function.identity(), (a, b) -> a, LinkedHashMap::new));
        if (!documents.containsKey(documentId)) {
            throw new CustomException(ErrorCode.DOCUMENT_NOT_FOUND);
        }
        List<CatalogEntry> entries = documents.values().stream()
                .filter(document -> document.getId().equals(documentId) || !waiting(document))
                .map(ReviewCandidateService::entry).toList();
        return new Catalog(entries, documents);
    }

    /**
     * 문서 목록 한 항목. 같은 글 열쇠({@code post_key})는 첨부의 게시글 주소, 없으면 자기 주소다(같은 글의 본문과 첨부가
     * 같은 글자를 갖는다). 둘 다 없으면 보내지 않는다.
     *
     * @param document 문서
     * @return 문서 목록 항목
     */
    public static CatalogEntry entry(Document document) {
        String title = blankToNull(document.getOriginTitle());
        return new CatalogEntry(document.getId(), title == null ? document.getOriginalName() : title,
                blankToNull(document.getOriginParentTitle()), blankToNull(document.getOriginBoard()),
                document.getSourcePostedAt() == null ? null : document.getSourcePostedAt().toString(),
                document.getAcademicYear(), document.getGroupKey(),
                Optional.ofNullable(blankToNull(document.getOriginParentUrl()))
                        .orElseGet(() -> blankToNull(document.getSourceUrl())));
    }

    // 표 앞뒤 줄. 읽지 못하면 묶음과 학년도 후보만 낸다
    private List<FastApiTableContext> tableContext(Long documentId) {
        try {
            return fastApiClient.getTableContext(documentId);
        } catch (RuntimeException e) {
            log.warn("표 앞뒤 줄을 읽지 못해 주석 후보 없이 만듭니다. documentId={}", documentId, e);
            return null;
        }
    }

    // ②③ 묶음 후보를 모으고, 물려받을 지난 판을 고른다
    private Plan plan(Long documentId, Long reviewId, FastApiGroupCandidatesResponse found, Catalog catalog,
                      List<FastApiTableContext> context) {
        List<ReviewCandidates.GroupCandidate> groups = groups(documentId, found, catalog);
        DocumentReview review = reviewRepository.findById(reviewId).orElseThrow();
        Document document = catalog.documents().get(documentId);
        ReviewDraft draft = ReviewDrafts.seed(ReviewDraft.read(review.getDraftJson()), document,
                members(document.getGroupKey(), documentId), ledger(documentId), context);
        Chosen chosen = choose(draft, groups, documentId);
        Long sourceId = source(chosen.memberIds(), catalog.documents());
        return new Plan(groups, found.year() == null ? null
                : new ReviewCandidates.YearChoice(found.year().year(), found.year().source()),
                found.years() == null ? List.of() : found.years().stream()
                        .map(year -> new ReviewCandidates.YearCandidate(year.year(), year.source(), year.evidence()))
                        .toList(), sourceId);
    }

    /**
     * AI 서버의 구성원을 묶음 값으로 모은다(AI 응답 순서). 묶음 값이 없는 구성원은 묶음 값 null인 후보 하나로 모은다.
     *
     * @param documentId 대상 문서
     * @param found      AI 서버 응답
     * @param catalog    문서 목록
     * @return 묶음 후보
     */
    private List<ReviewCandidates.GroupCandidate> groups(Long documentId, FastApiGroupCandidatesResponse found,
                                                         Catalog catalog) {
        Set<Long> weak = found.weak() == null ? Set.of() : found.weak().stream().map(item -> parseId(item.documentId()))
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<String, List<ReviewCandidates.Member>> grouped = new LinkedHashMap<>();
        for (FastApiGroupCandidatesResponse.Member member : found.members() == null
                ? List.<FastApiGroupCandidatesResponse.Member>of() : found.members()) {
            Long id = parseId(member.documentId());
            if (id == null || id.equals(documentId)) {
                continue;
            }
            Document document = catalog.documents().get(id);
            FastApiGroupCandidatesResponse.Signals signals = member.signals();
            grouped.computeIfAbsent(member.groupKey(), key -> new ArrayList<>()).add(new ReviewCandidates.Member(id,
                    member.title(), member.academicYear(),
                    document == null || document.getSourcePostedAt() == null ? null
                            : document.getSourcePostedAt().toString(),
                    member.groupKey(), member.edition(), member.renamed(),
                    signals == null ? new ReviewCandidates.Signals(false, false, false, false)
                            : new ReviewCandidates.Signals(signals.title(), signals.header(), signals.body(),
                            signals.boardFormat()),
                    member.evidence() == null ? Map.of() : member.evidence(), weak.contains(id)));
        }
        List<ReviewCandidates.GroupCandidate> groups = new ArrayList<>();
        grouped.forEach((key, members) -> {
            List<Document> inGroup = key == null ? List.of() : catalog.documents().values().stream()
                    .filter(document -> key.equals(document.getGroupKey()) && !waiting(document)).toList();
            List<Integer> years = (key == null ? members.stream().map(ReviewCandidates.Member::academicYear)
                    : inGroup.stream().map(Document::getAcademicYear))
                    .filter(Objects::nonNull).collect(Collectors.toCollection(TreeSet::new)).stream().toList();
            groups.add(new ReviewCandidates.GroupCandidate(key, key == null ? members.size() : inGroup.size(), years,
                    members));
        });
        return groups;
    }

    // 물려받기를 볼 묶음: 초안에 묶음이 있으면 그 묶음, 없으면 묶음 후보 첫째
    private Chosen choose(ReviewDraft draft, List<ReviewCandidates.GroupCandidate> groups, Long documentId) {
        String key = draft.groupKey() != null ? draft.groupKey() : groups.isEmpty() ? null : groups.get(0).groupKey();
        Optional<ReviewCandidates.GroupCandidate> candidate = draft.groupKey() != null
                ? groups.stream().filter(group -> draft.groupKey().equals(group.groupKey())).findFirst()
                : groups.stream().findFirst();
        Set<Long> ids = new TreeSet<>(key == null ? List.of() : members(key, documentId));
        candidate.ifPresent(group -> group.members().forEach(member -> ids.add(member.documentId())));
        ids.remove(documentId);
        return new Chosen(key, List.copyOf(ids));
    }

    /**
     * 물려받을 지난 판: 고른 묶음의 문서 가운데 대장이 있는 문서에서 학년도가 가장 큰 것(같으면 번호가 큰 것).
     *
     * @param memberIds 고른 묶음의 다른 문서
     * @param documents 살아 있는 문서
     * @return 지난 판 문서 번호. 없으면 null
     */
    private Long source(List<Long> memberIds, Map<Long, Document> documents) {
        if (memberIds.isEmpty()) {
            return null;
        }
        Set<Long> withLedger = new HashSet<>();
        ledgerRepository.findAllByDocumentIdIn(memberIds).forEach(ledger -> withLedger.add(ledger.getDocumentId()));
        return memberIds.stream().filter(withLedger::contains).map(documents::get).filter(Objects::nonNull)
                .max(Comparator.comparing((Document document) -> document.getAcademicYear(),
                        Comparator.nullsFirst(Comparator.naturalOrder())).thenComparing(Document::getId))
                .map(Document::getId).orElse(null);
    }

    private NotesInheritance.Result inherit(Long sourceId, List<FastApiTableContext> context) {
        if (sourceId == null || context == null) {
            return null;
        }
        try {
            return inheritance.inherit(sourceId, context);
        } catch (RuntimeException e) {
            log.warn("지난 판 대장을 물려받지 못해 기호 규칙 후보만 씁니다. fromDocumentId={}", sourceId, e);
            return null;
        }
    }

    // ④⑤ 후보를 저장하고 초안의 빈 칸만 채운다. 그사이 관리자가 저장한 초안 위에 채우도록 문서를 잠그고 다시 읽는다
    private void save(Long documentId, Long reviewId, Plan plan, List<FastApiTableContext> context,
                      NotesInheritance.Result inherited) {
        Document document = documentRepository.lockActive(documentId)
                .orElseThrow(() -> new CustomException(ErrorCode.DOCUMENT_NOT_FOUND));
        DocumentReview review = reviewRepository.findById(reviewId).orElseThrow();
        if (review.getState() != DocumentReview.State.OPEN) {
            review.failCandidates(FAILED);
            return;
        }
        Map<Integer, ReviewCandidates.InheritedTable> inheritedTables = new TreeMap<>();
        if (inherited != null) {
            inherited.tables().forEach(table -> inheritedTables.put(table.tableNumber(),
                    new ReviewCandidates.InheritedTable(inherited.fromDocumentId(), table.fromTableNumber(),
                            table.after().stream().map(FastApiTableContext.Line::key).toList(),
                            table.before().stream().map(FastApiTableContext.Line::key).toList())));
        }
        ReviewCandidates candidates = new ReviewCandidates(plan.groups(), plan.yearChosen(), plan.years(),
                inherited == null ? null
                        : new ReviewCandidates.InheritedFrom(inherited.fromDocumentId(), inherited.fromAcademicYear()),
                inheritedTables);

        ReviewDraft before = ReviewDraft.read(review.getDraftJson());
        ReviewDraft seeded = ReviewDrafts.seed(before, document, members(document.getGroupKey(), documentId),
                ledger(documentId), context);
        ReviewDraft filled = fill(seeded, candidates, documentId, context, inherited);
        review.completeCandidates(candidates.toJson());
        if (!filled.equals(before)) {
            review.saveDraft(filled.toJson(), review.getDraftVersion());
        }
    }

    /**
     * 초안의 빈 칸만 후보 첫째로 채운다. 묶음은 묶음 후보 첫째(묶음 값이 있을 때), 학년도는 AI 서버가 고른 해, 주석은 표마다
     * 물려받은 줄이 있으면 그 줄, 없으면 기호 규칙 후보다. 정한 칸(값이 있는 칸, 열쇠가 있는 표)은 그대로 둔다.
     *
     * @param draft      지금 초안(DB 값으로 채운 뒤)
     * @param candidates 후보
     * @param documentId 대상 문서
     * @param context    이 문서의 table-context. 읽지 못했으면 null
     * @param inherited  물려받기 결과. 없으면 null
     * @return 채운 초안
     */
    ReviewDraft fill(ReviewDraft draft, ReviewCandidates candidates, Long documentId,
                     List<FastApiTableContext> context, NotesInheritance.Result inherited) {
        ReviewDraft filled = draft;
        if (filled.groupKey() == null && !candidates.group().isEmpty() && candidates.group().get(0).groupKey() != null) {
            ReviewCandidates.GroupCandidate first = candidates.group().get(0);
            Set<Long> ids = new TreeSet<>(members(first.groupKey(), documentId));
            first.members().forEach(member -> ids.add(member.documentId()));
            ids.remove(documentId);
            filled = filled.withGroup(first.groupKey(), List.copyOf(ids));
        }
        if (filled.academicYear() == null && candidates.yearChosen() != null) {
            filled = filled.withAcademicYear(candidates.yearChosen().year());
        }
        if (context == null) {
            return filled;
        }
        ReviewDraft.Notes notes = filled.notes() != null ? filled.notes()
                : new ReviewDraft.Notes(true, inherited != null && inherited.beforeReviewed(), Map.of());
        Map<Integer, ReviewDraft.Table> tables = new TreeMap<>(notes.tables());
        Map<Integer, NotesInheritance.TableResult> byTable = inherited == null ? Map.of()
                : inherited.tables().stream().collect(Collectors.toMap(NotesInheritance.TableResult::tableNumber,
                Function.identity()));
        for (FastApiTableContext table : context) {
            if (tables.containsKey(table.tableNumber())) {
                continue;
            }
            NotesInheritance.TableResult found = byTable.get(table.tableNumber());
            tables.put(table.tableNumber(), found != null
                    ? new ReviewDraft.Table(lines(found.after(), TableNote.Source.INHERITED),
                    lines(found.before(), TableNote.Source.INHERITED))
                    : new ReviewDraft.Table(lines(ReviewDrafts.lines(table, TableNote.Side.AFTER).stream()
                    .filter(FastApiTableContext.Line::candidate).toList(), TableNote.Source.RULE), List.of()));
        }
        return filled.withNotes(new ReviewDraft.Notes(notes.afterReviewed(), notes.beforeReviewed(), tables));
    }

    private void fail(Long reviewId, String reason) {
        transactionTemplate.executeWithoutResult(status -> reviewRepository.findById(reviewId)
                .ifPresent(review -> review.failCandidates(reason)));
    }

    // ---- 도우미

    private List<Long> members(String groupKey, Long documentId) {
        if (groupKey == null) {
            return List.of();
        }
        return documentRepository.findGroup(groupKey).stream().filter(document -> !waiting(document))
                .map(Document::getId).filter(id -> !id.equals(documentId)).toList();
    }

    private LedgerSnapshot ledger(Long documentId) {
        return ledgerRepository.findById(documentId).map(found -> LedgerSnapshot.read(found,
                        noteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(documentId)))
                .orElse(null);
    }

    private static List<ReviewDraft.Line> lines(List<FastApiTableContext.Line> lines, TableNote.Source source) {
        return lines.stream().map(line -> new ReviewDraft.Line(line.n(), line.text(), source)).toList();
    }

    private static boolean waiting(Document document) {
        return document.getReviewStatus() == DocumentReviewStatus.PENDING
                || document.getReviewStatus() == DocumentReviewStatus.REJECTED;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static Long parseId(String value) {
        try {
            return value == null ? null : Long.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 시작한 후보 만들기.
     *
     * @param reviewId         검토 번호
     * @param candidatesStatus 후보 만들기 상태
     */
    public record Started(Long reviewId, DocumentReview.CandidatesStatus candidatesStatus) {
    }

    // 문서 목록과 번호로 찾는 살아 있는 문서
    private record Catalog(List<CatalogEntry> entries, Map<Long, Document> documents) {
    }

    // 묶음 후보와 학년도 후보, 물려받을 지난 판
    private record Plan(List<ReviewCandidates.GroupCandidate> groups, ReviewCandidates.YearChoice yearChosen,
                        List<ReviewCandidates.YearCandidate> years, Long sourceId) {
    }

    // 물려받기를 볼 묶음 값과 그 묶음의 다른 문서
    private record Chosen(String key, List<Long> memberIds) {
    }
}

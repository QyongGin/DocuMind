package com.documind.documind.domain.document.change;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.change.DocumentChange.Method;
import com.documind.documind.domain.document.change.DocumentChange.Status;
import com.documind.documind.domain.document.change.DocumentChangeItem.Field;
import com.documind.documind.domain.document.change.DocumentChangeItem.IndexStatus;
import com.documind.documind.domain.document.review.DocumentReview;
import com.documind.documind.domain.document.review.DocumentReviewRepository;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiUploadResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 반영 엔진(#350). 문서마다 목표 값을 받아 DB에 먼저 쓰고, 색인(AI 서버)은 뒤에서 넣는다. DB가 원본이고 색인은 사본이다.
 *
 * <p>방법은 바뀐 칸으로 서버가 고른다.</p>
 * <table>
 *   <caption>방법 고르기</caption>
 *   <tr><th>바뀐 칸</th><th>방법</th></tr>
 *   <tr><td>주석 대장, 검색 제외(승인 포함)</td><td>다시 색인(DELETE 뒤 POST, 원본 필요)</td></tr>
 *   <tr><td>묶음 값, 학년도</td><td>메타데이터만(PATCH, 학년도면 표 소개 글 다시 만들기)</td></tr>
 *   <tr><td>대표 문서, 검토 상태만</td><td>DB만(바로 끝)</td></tr>
 * </table>
 *
 * <p>순서: ① 한 트랜잭션에서 문서 행을 잠그고, 진행 중인 반영이 있으면 409, 목표 값을 쓰고 변경 기록과 항목(전후 값)을
 * 남긴다. 「승인됨」은 쓰지 않고 미룬다(색인이 끝나기 전에 해 탭에 끼지 않게). ② 문서 처리 실행기에서 다시 색인 문서 먼저,
 * 메타데이터 문서 다음으로 AI 서버를 부른다. ③ 모두 성공하면 반영됨으로 끝내고 미룬 승인을 쓴다. 중간에 실패하면 DB를 앞
 * 값으로 돌리고 이미 넣은 문서를 앞 값으로 다시 넣는다(FAILED). 돌리기까지 실패하면 MISMATCH로 남기고 「색인 맞추기」가
 * 고친다.</p>
 */
@Slf4j
@Service
public class DocumentChangeService {

    private static final ObjectMapper JSON = new ObjectMapper();
    // 색인에 들어가는 칸. 나머지(대표 문서, 검토 상태)는 DB에만 있다
    private static final Set<Field> INDEXED = EnumSet.of(Field.GROUP_KEY, Field.ACADEMIC_YEAR, Field.SEARCH_EXCLUDED,
            Field.NOTES_LEDGER);
    private static final Set<Field> REINDEX_FIELDS = EnumSet.of(Field.SEARCH_EXCLUDED, Field.NOTES_LEDGER);
    // 되돌리지 않는 종류(5-4절)
    private static final Set<DocumentChange.Kind> NOT_REVERTIBLE = EnumSet.of(DocumentChange.Kind.IMPORT,
            DocumentChange.Kind.INDEX_SYNC);
    private static final String UNEXPECTED = "AI 서버에 넣지 못했어요.";
    private static final String QUEUE_FULL = "반영을 기다리는 일이 많아 시작하지 못했어요. 잠시 뒤 다시 해 주세요.";

    private final ChangeDocumentRepository lockRepository;
    private final DocumentRepository documentRepository;
    private final DocumentChangeRepository changeRepository;
    private final DocumentChangeItemRepository itemRepository;
    private final DocumentReviewRepository reviewRepository;
    private final UserRepository userRepository;
    private final DocumentChangeWriter writer;
    private final ChangeIndexer indexer;
    private final OriginalFiles originalFiles;
    private final IndexLedgerGuard ledgerGuard;
    private final TransactionTemplate transactionTemplate;
    private final Executor executor;

    /**
     * @param lockRepository      문서 행 잠금과 일괄 갱신
     * @param documentRepository  문서
     * @param changeRepository    반영 기록
     * @param itemRepository      반영 항목
     * @param reviewRepository    반영이 끝나면 닫을 검토
     * @param userRepository      기록을 남긴 관리자 이름
     * @param writer              DB 쓰기
     * @param indexer             색인 넣기
     * @param originalFiles       원본 파일
     * @param ledgerGuard         색인에만 있는 주석 대장 지키기(색인 맞추기)
     * @param transactionTemplate 단계마다 트랜잭션
     * @param executor            문서 처리 실행기(업로드와 한 줄로 서서 AI 서버를 겹쳐 쓰지 않는다)
     */
    public DocumentChangeService(ChangeDocumentRepository lockRepository, DocumentRepository documentRepository,
                                 DocumentChangeRepository changeRepository, DocumentChangeItemRepository itemRepository,
                                 DocumentReviewRepository reviewRepository, UserRepository userRepository,
                                 DocumentChangeWriter writer, ChangeIndexer indexer, OriginalFiles originalFiles,
                                 IndexLedgerGuard ledgerGuard, TransactionTemplate transactionTemplate,
                                 @Qualifier("documentProcessingExecutor") Executor executor) {
        this.lockRepository = lockRepository;
        this.documentRepository = documentRepository;
        this.changeRepository = changeRepository;
        this.itemRepository = itemRepository;
        this.reviewRepository = reviewRepository;
        this.userRepository = userRepository;
        this.writer = writer;
        this.indexer = indexer;
        this.originalFiles = originalFiles;
        this.ledgerGuard = ledgerGuard;
        this.transactionTemplate = transactionTemplate;
        this.executor = executor;
    }

    /**
     * 반영한다. DB는 돌려줄 때 이미 뒤 값이고, 색인은 뒤에서 넣는다({@link #find}로 진행을 본다).
     *
     * @param command 반영 요청
     * @return 반영 번호, 지금 상태, 고른 방법
     * @throws CustomException 없는 문서 DOCUMENT_NOT_FOUND, 진행 중인 반영 CHANGE_IN_PROGRESS, 다시 색인할 문서에 원본이 없으면
     *                         ORIGINAL_FILE_MISSING. 이때는 아무것도 바뀌지 않는다
     */
    public ChangeResult apply(ChangeCommand command) {
        Run run = transactionTemplate.execute(status -> start(command));
        if (run.result().status() == Status.APPLYING) {
            submit(run, () -> index(run));
        }
        return run.result();
    }

    /**
     * 색인을 지금 DB 값에 맞춘다(색인 맞추기). 원본이 있는 문서는 지우고 다시 색인하고, 없는 문서는 묶음 값과 학년도를
     * PATCH한다. DB는 바꾸지 않으며 같은 문서를 여러 번 맞춰도 결과가 같다. 원본이 있어도 DB에 주석 대장이 없고 색인에만 대장
     * 표시가 있는 문서(확인하지 못한 문서 포함)는 다시 색인하면 그 대장이 사라지므로 PATCH만 하고, 반영 항목 NOTES_LEDGER에
     * {@link IndexStatus#LEDGER_KEPT}로 남긴다.
     *
     * @param documentIds 문서 번호(1~200개, 겹친 번호는 하나로 본다)
     * @param createdBy   요청한 관리자(users.id)
     * @return 반영 번호와 상태
     * @throws CustomException 없는 문서 DOCUMENT_NOT_FOUND, 진행 중인 반영 CHANGE_IN_PROGRESS
     */
    public ChangeResult syncIndex(List<Long> documentIds, Long createdBy) {
        List<Long> ids = documentIds.stream().distinct().toList();
        Set<Long> keepLedger = ledgerKept(ids);
        Run run = transactionTemplate.execute(status -> startSync(ids, keepLedger, createdBy));
        submit(run, () -> sync(run));
        return run.result();
    }

    /**
     * 반영 하나를 항목과 함께 읽는다.
     *
     * @param changeId 반영 번호
     * @return 반영 기록
     * @throws CustomException 없으면 CHANGE_NOT_FOUND
     */
    public DocumentChangeResponse find(Long changeId) {
        return transactionTemplate.execute(status -> {
            DocumentChange change = changeRepository.findById(changeId)
                    .orElseThrow(() -> new CustomException(ErrorCode.CHANGE_NOT_FOUND));
            List<DocumentChangeItem> items = itemRepository.findAllByChangeIdOrderByIdAsc(changeId);
            return response(change, items);
        });
    }

    /**
     * 반영 목록(최신순, 항목 없이).
     *
     * @param documentId 그 문서를 건드린 반영만. 거르지 않으면 null
     * @param groupKey   그 묶음 값을 바꿨거나 지금 그 묶음 문서를 건드린 반영만. 거르지 않으면 null
     * @param page       쪽 번호(0부터)
     * @param size       쪽 크기(1~100)
     * @return 반영 한 쪽
     */
    public DocumentChangeListResponse list(Long documentId, String groupKey, int page, int size) {
        return transactionTemplate.execute(status -> {
            Page<DocumentChange> changes = changeRepository.search(documentId, groupKey, Field.GROUP_KEY,
                    PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "id")));
            List<DocumentChangeListResponse.Entry> entries = changes.getContent().stream()
                    .map(change -> DocumentChangeListResponse.Entry.of(
                            response(change, itemRepository.findAllByChangeIdOrderByIdAsc(change.getId()))))
                    .toList();
            return new DocumentChangeListResponse(entries, changes.getTotalElements(), page, size);
        });
    }

    /**
     * 반영 하나를 되돌린다(5-4절). 항목의 앞 값을 목표로 같은 규칙(방법 고르기, 순서, 실패 처리)으로 반영하고, 성공하면 원래
     * 반영을 REVERTED로 둔다. 검토 대기로 돌아간 문서는 열린 검토가 없으면 새로 연다.
     *
     * @param changeId  되돌릴 반영
     * @param createdBy 요청한 관리자(users.id)
     * @return 새 반영(REVERT)의 번호, 상태, 방법
     * @throws CustomException 없으면 CHANGE_NOT_FOUND, 반영됨이 아니거나 대장 넣기, 색인 맞추기면 CHANGE_NOT_REVERTIBLE, 뒤에
     *                         같은 문서를 건드린 반영이 있으면 CHANGE_NOT_LATEST({@code detail.blockingChangeId}), 그 밖은
     *                         {@link #apply}와 같다
     */
    public ChangeResult revert(Long changeId, Long createdBy) {
        ChangeCommand command = transactionTemplate.execute(status -> {
            DocumentChange change = changeRepository.findById(changeId)
                    .orElseThrow(() -> new CustomException(ErrorCode.CHANGE_NOT_FOUND));
            requireRevertible(change);
            Map<Long, Map<Field, String>> beforeValues = new LinkedHashMap<>();
            for (DocumentChangeItem item : itemRepository.findAllByChangeIdOrderByIdAsc(changeId)) {
                beforeValues.computeIfAbsent(item.getDocumentId(), id -> new EnumMap<>(Field.class))
                        .put(item.getField(), item.getBeforeValue());
            }
            List<ChangeTarget> targets = beforeValues.entrySet().stream()
                    .map(entry -> ChangeTarget.ofItemValues(entry.getKey(), entry.getValue())).toList();
            return ChangeCommand.of(DocumentChange.Kind.REVERT, write(Map.of("revertsChangeId", changeId)),
                    createdBy, targets).reverting(changeId);
        });
        return apply(command);
    }

    // ---- ① 시작(트랜잭션 하나)

    private Run start(ChangeCommand command) {
        List<Long> ids = command.targets().stream().map(ChangeTarget::documentId).toList();
        Map<Long, Document> documents = lock(ids);
        if (command.revertsChangeId() != null) {
            // 문서를 잠근 뒤 다시 본다. 같은 반영을 두 번 되돌리거나 그 사이에 새 반영이 끼면 여기서 막힌다
            requireRevertible(changeRepository.findById(command.revertsChangeId())
                    .orElseThrow(() -> new CustomException(ErrorCode.CHANGE_NOT_FOUND)));
        }
        Map<Long, DocumentChangeWriter.State> before = new LinkedHashMap<>();
        documents.values().forEach(document -> before.put(document.getId(), writer.read(document)));

        List<Long> clearReview = writer.write(documents, command.targets(), true);

        Map<Long, List<Diff>> diffs = new LinkedHashMap<>();
        for (ChangeTarget target : command.targets()) {
            diffs.put(target.documentId(), diff(before.get(target.documentId()), documents.get(target.documentId()),
                    target));
        }
        List<Plan> plans = plans(diffs);
        requireOriginals(plans, documents);
        Method method = overall(plans);

        DocumentChange change = command.revertsChangeId() == null
                ? DocumentChange.start(command.kind(), method, command.requestJson(), command.createdBy())
                : DocumentChange.startRevert(command.revertsChangeId(), method, command.requestJson(),
                command.createdBy());
        change.recordPreview(command.previewJson());
        changeRepository.save(change);
        diffs.forEach((documentId, documentDiffs) -> documentDiffs.forEach(diff -> itemRepository.save(
                DocumentChangeItem.of(change.getId(), documentId, diff.field(), diff.before(), diff.after(),
                        INDEXED.contains(diff.field()) ? IndexStatus.PENDING : IndexStatus.SKIPPED))));
        diffs.forEach((documentId, documentDiffs) -> {
            if (documentDiffs.stream().anyMatch(diff -> diff.field() == Field.NOTES_LEDGER)) {
                writer.stampLedger(documentId, change.getId());
            }
        });

        List<Long> reindexing = plans.stream().filter(plan -> plan.method() == Method.REINDEX).map(Plan::documentId)
                .toList();
        if (method == Method.DB_ONLY) {
            complete(change, command, Map.of(), documents);
        }
        writer.finish(reindexing, clearReview);
        return new Run(new ChangeResult(change.getId(), change.getStatus(), method, documentMethods(diffs, plans)),
                change.getId(), plans, command);
    }

    private Map<Long, Document> lock(List<Long> ids) {
        Map<Long, Document> documents = lockRepository.lockActive(ids).stream()
                .collect(Collectors.toMap(Document::getId, Function.identity(), (a, b) -> a, LinkedHashMap::new));
        if (documents.size() != ids.size()) {
            throw new CustomException(ErrorCode.DOCUMENT_NOT_FOUND);
        }
        List<Long> busy = itemRepository.findDocumentIdsInChanges(ids, Status.APPLYING);
        if (!busy.isEmpty()) {
            throw new CustomException(ErrorCode.CHANGE_IN_PROGRESS, "이 문서는 반영 중이에요. 문서 " + busy);
        }
        return documents;
    }

    // 쓰기 전과 뒤의 값이 다른 칸. 미룬 승인과 일괄 갱신으로 비울 검토 상태는 엔티티에 아직 없으므로 목표 값을 쓴다
    private List<Diff> diff(DocumentChangeWriter.State before, Document document, ChangeTarget target) {
        Map<Field, String> after = new EnumMap<>(Field.class);
        after.putAll(writer.read(document).values());
        if (target.has(Field.REVIEW_STATUS)) {
            after.put(Field.REVIEW_STATUS, target.values().get(Field.REVIEW_STATUS));
        }
        List<Diff> diffs = new ArrayList<>();
        for (Field field : Field.values()) {
            if (!before.same(field, after.get(field))) {
                diffs.add(new Diff(field, before.values().get(field), after.get(field)));
            }
        }
        return diffs;
    }

    // 문서마다 방법. 다시 색인 문서가 먼저다
    private static List<Plan> plans(Map<Long, List<Diff>> diffs) {
        List<Plan> plans = new ArrayList<>();
        diffs.forEach((documentId, documentDiffs) -> {
            Set<Field> fields = documentDiffs.stream().map(Diff::field)
                    .collect(Collectors.toCollection(() -> EnumSet.noneOf(Field.class)));
            Method method = fields.stream().anyMatch(REINDEX_FIELDS::contains) ? Method.REINDEX
                    : fields.contains(Field.GROUP_KEY) || fields.contains(Field.ACADEMIC_YEAR) ? Method.METADATA
                    : Method.DB_ONLY;
            plans.add(new Plan(documentId, method, fields.contains(Field.GROUP_KEY),
                    fields.contains(Field.ACADEMIC_YEAR)));
        });
        plans.sort(Comparator.comparingInt(plan -> plan.method() == Method.REINDEX ? 0 : 1));
        return plans;
    }

    private void requireOriginals(List<Plan> plans, Map<Long, Document> documents) {
        List<Long> missing = plans.stream().filter(plan -> plan.method() == Method.REINDEX)
                .map(Plan::documentId).filter(id -> originalFiles.find(documents.get(id)).isEmpty()).toList();
        if (!missing.isEmpty()) {
            throw new CustomException(ErrorCode.ORIGINAL_FILE_MISSING,
                    "원본이 서버에 없어 다시 색인할 수 없어요. 문서 " + missing);
        }
    }

    private static Method overall(List<Plan> plans) {
        boolean reindex = plans.stream().anyMatch(plan -> plan.method() == Method.REINDEX);
        boolean metadata = plans.stream().anyMatch(plan -> plan.method() == Method.METADATA);
        if (reindex && metadata) {
            return Method.MIXED;
        }
        return reindex ? Method.REINDEX : metadata ? Method.METADATA : Method.DB_ONLY;
    }

    // 바뀐 칸이 없는 문서도 DB만으로 적는다
    private static Map<Long, Method> documentMethods(Map<Long, List<Diff>> diffs, List<Plan> plans) {
        Map<Long, Method> methods = new LinkedHashMap<>();
        diffs.keySet().forEach(id -> methods.put(id, Method.DB_ONLY));
        plans.forEach(plan -> methods.put(plan.documentId(), plan.method()));
        return methods;
    }

    // ---- ② 색인 넣기(문서 처리 실행기)

    private void submit(Run run, Runnable task) {
        try {
            executor.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    log.error("반영 색인 중 예상하지 못한 오류. changeId={}", run.changeId(), e);
                    transactionTemplate.executeWithoutResult(status -> changeRepository.findById(run.changeId())
                            .filter(change -> change.getStatus() == Status.APPLYING)
                            .ifPresent(change -> change.markMismatch(UNEXPECTED)));
                }
            });
        } catch (RejectedExecutionException e) {
            log.warn("반영 색인을 시작하지 못해 DB를 되돌립니다. changeId={}", run.changeId(), e);
            if (run.command() == null) {
                transactionTemplate.executeWithoutResult(status -> changeRepository.findById(run.changeId())
                        .ifPresent(change -> change.markFailed(QUEUE_FULL)));
                failSyncProcessing(run);
                return;
            }
            rollBack(run, List.of(), null, new CustomException(ErrorCode.FASTAPI_UNAVAILABLE, QUEUE_FULL));
        }
    }

    private void index(Run run) {
        Map<Long, Pushed> pushed = new HashMap<>();
        List<Plan> done = new ArrayList<>();
        for (Plan plan : run.plans()) {
            if (plan.method() == Method.DB_ONLY) {
                continue;
            }
            try {
                pushed.put(plan.documentId(), push(plan));
            } catch (RuntimeException e) {
                log.warn("반영 색인 실패. 앞 값으로 돌립니다. changeId={} documentId={}", run.changeId(), plan.documentId(), e);
                rollBack(run, done, plan, e);
                return;
            }
            done.add(plan);
            markItems(run.changeId(), plan.documentId(), IndexStatus.DONE);
        }
        transactionTemplate.executeWithoutResult(status -> {
            DocumentChange change = changeRepository.findById(run.changeId()).orElseThrow();
            Map<Long, Document> documents = documentRepository.findAllById(
                    run.plans().stream().map(Plan::documentId).toList()).stream()
                    .collect(Collectors.toMap(Document::getId, Function.identity()));
            complete(change, run.command(), pushed, documents);
        });
    }

    private Pushed push(Plan plan) {
        long started = System.nanoTime();
        if (plan.method() == Method.REINDEX) {
            FastApiUploadResponse response = indexer.reindex(plan.documentId());
            return new Pushed(response, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        }
        indexer.patch(plan.documentId(), plan.groupKey(), plan.academicYear());
        return new Pushed(null, 0);
    }

    // ③ 성공: 반영됨, 다시 색인 문서는 처리 끝, 미룬 승인, 검토 닫기, 되돌린 반영 표시
    private void complete(DocumentChange change, ChangeCommand command, Map<Long, Pushed> pushed,
                          Map<Long, Document> documents) {
        pushed.forEach((documentId, result) -> {
            Document document = documents.get(documentId);
            if (document != null && result.response() != null) {
                document.completeProcessing(result.response().getChunks(), result.elapsedMs());
                document.recordNotesLedgerMissing(result.response().getNotesLedgerMissing());
            }
        });
        for (DocumentChangeItem item : itemRepository.findAllByChangeIdOrderByIdAsc(change.getId())) {
            if (item.getIndexStatus() == IndexStatus.PENDING) {
                item.markIndexStatus(IndexStatus.DONE);
            }
            if (item.getField() == Field.REVIEW_STATUS
                    && DocumentReviewStatus.APPROVED.name().equals(item.getAfterValue())) {
                writer.approve(documents.get(item.getDocumentId()));
            }
        }
        if (command.reviewId() != null) {
            reviewRepository.findById(command.reviewId()).ifPresent(review -> review.close(change.getId()));
        }
        if (change.getRevertsChangeId() != null) {
            changeRepository.findById(change.getRevertsChangeId()).ifPresent(DocumentChange::markReverted);
            reopenReviews(change);
        }
        change.markApplied();
    }

    // ---- 실패: DB를 앞 값으로 돌리고(트랜잭션 C), 넣은 문서와 실패한 문서를 앞 값으로 다시 넣는다

    private void rollBack(Run run, List<Plan> done, Plan failed, RuntimeException error) {
        boolean unreadable = failed != null && failed.method() == Method.REINDEX
                && error instanceof CustomException custom && custom.getErrorCode() == ErrorCode.DOCUMENT_UNREADABLE;
        transactionTemplate.executeWithoutResult(status -> restoreDatabase(run.changeId()));

        // 실패한 다시 색인 문서는 이미 지워졌으므로 앞 값으로 다시 넣는다. 실패한 PATCH는 색인을 바꾸지 않았으므로 두고,
        // AI 서버가 읽지 못한 문서(422)는 다시 해도 같으므로 넣지 않는다
        List<Plan> repush = new ArrayList<>(done);
        if (failed != null && failed.method() == Method.REINDEX && !unreadable) {
            repush.add(failed);
        }
        Map<Long, Pushed> restored = new HashMap<>();
        List<Long> broken = new ArrayList<>();
        if (unreadable) {
            broken.add(failed.documentId());
        }
        for (Plan plan : repush) {
            try {
                restored.put(plan.documentId(), push(plan));
            } catch (RuntimeException e) {
                log.warn("반영 되돌림 실패. 어긋남이 남습니다. changeId={} documentId={}", run.changeId(),
                        plan.documentId(), e);
                broken.add(plan.documentId());
            }
        }
        String reason = (failed == null ? "" : "문서 " + failed.documentId() + ": ") + reason(error);
        transactionTemplate.executeWithoutResult(status -> finishRollBack(run, restored, broken, reason));
    }

    private void restoreDatabase(Long changeId) {
        Map<Long, Map<Field, String>> beforeValues = new LinkedHashMap<>();
        for (DocumentChangeItem item : itemRepository.findAllByChangeIdOrderByIdAsc(changeId)) {
            beforeValues.computeIfAbsent(item.getDocumentId(), id -> new EnumMap<>(Field.class))
                    .put(item.getField(), item.getBeforeValue());
        }
        if (beforeValues.isEmpty()) {
            return;
        }
        Map<Long, Document> documents = lockRepository.lockActive(beforeValues.keySet()).stream()
                .collect(Collectors.toMap(Document::getId, Function.identity()));
        List<ChangeTarget> targets = beforeValues.entrySet().stream()
                .filter(entry -> documents.containsKey(entry.getKey()))
                .map(entry -> ChangeTarget.ofItemValues(entry.getKey(), entry.getValue())).toList();
        List<Long> clearReview = writer.write(documents, targets, false);
        writer.finish(List.of(), clearReview);
    }

    private void finishRollBack(Run run, Map<Long, Pushed> restored, List<Long> broken, String reason) {
        DocumentChange change = changeRepository.findById(run.changeId()).orElseThrow();
        for (Plan plan : run.plans()) {
            Document document = documentRepository.findById(plan.documentId()).orElse(null);
            if (document == null || plan.method() != Method.REINDEX) {
                continue;
            }
            Pushed result = restored.get(plan.documentId());
            if (broken.contains(plan.documentId())) {
                document.failProcessing(0, "색인을 되돌리지 못했어요. 색인 맞추기를 해 주세요.");
            } else if (result != null) {
                document.completeProcessing(result.response().getChunks(), result.elapsedMs());
                document.recordNotesLedgerMissing(result.response().getNotesLedgerMissing());
            } else {
                // 색인을 건드리기 전에 멈춘 문서는 처리 상태만 되돌린다
                document.completeProcessing(document.getChunkCount(), elapsedOf(document));
            }
        }
        for (DocumentChangeItem item : itemRepository.findAllByChangeIdOrderByIdAsc(run.changeId())) {
            item.markIndexStatus(broken.contains(item.getDocumentId()) ? IndexStatus.FAILED : IndexStatus.ROLLED_BACK);
        }
        if (broken.isEmpty()) {
            change.markFailed(reason);
        } else {
            change.markMismatch(reason + " 되돌리지 못한 문서 " + broken + ". 색인 맞추기를 해 주세요.");
        }
    }

    // ---- 색인 맞추기

    // 다시 색인하면 색인의 주석 대장이 사라질 문서: 원본이 있고 DB에 대장이 없는데 색인에 대장 표시가 있다. 잠그기 전에 AI 서버를
    // 부른다. 읽지 못하면 다시 색인하지 않는 쪽으로 둔다(PATCH도 실패하면 그 문서는 FAILED로 남는다)
    private Set<Long> ledgerKept(List<Long> ids) {
        Set<Long> kept = new HashSet<>();
        for (Document document : documentRepository.findAllById(ids)) {
            if (originalFiles.find(document).isEmpty()) {
                continue;
            }
            try {
                if (ledgerGuard.indexOnly(document.getId())) {
                    kept.add(document.getId());
                }
            } catch (RuntimeException e) {
                log.warn("색인 요약을 읽지 못해 다시 색인하지 않습니다. documentId={}", document.getId(), e);
                kept.add(document.getId());
            }
        }
        return kept;
    }

    private Run startSync(List<Long> ids, Set<Long> keepLedger, Long createdBy) {
        if (ids.isEmpty() || ids.size() > 200) {
            throw new IllegalArgumentException("색인 맞추기 문서는 1~200개여야 합니다.");
        }
        Map<Long, Document> documents = lock(ids);
        List<Plan> plans = new ArrayList<>();
        for (Document document : documents.values()) {
            Method method = originalFiles.find(document).isPresent() && !keepLedger.contains(document.getId())
                    ? Method.REINDEX : Method.METADATA;
            plans.add(new Plan(document.getId(), method, true, true));
        }
        plans.sort(Comparator.comparingInt(plan -> plan.method() == Method.REINDEX ? 0 : 1));
        Method method = overall(plans);
        DocumentChange change = changeRepository.save(DocumentChange.start(DocumentChange.Kind.INDEX_SYNC, method,
                write(Map.of("documentIds", ids)), createdBy));
        for (Plan plan : plans) {
            DocumentChangeWriter.State state = writer.read(documents.get(plan.documentId()));
            Set<Field> fields = plan.method() == Method.REINDEX ? INDEXED : EnumSet.of(Field.GROUP_KEY, Field.ACADEMIC_YEAR);
            for (Field field : Field.values()) {
                if (fields.contains(field)) {
                    String value = state.values().get(field);
                    itemRepository.save(DocumentChangeItem.of(change.getId(), plan.documentId(), field, value, value,
                            IndexStatus.PENDING));
                }
            }
            if (keepLedger.contains(plan.documentId())) {
                itemRepository.save(DocumentChangeItem.of(change.getId(), plan.documentId(), Field.NOTES_LEDGER, null,
                        null, IndexStatus.LEDGER_KEPT));
            }
        }
        writer.finish(plans.stream().filter(plan -> plan.method() == Method.REINDEX).map(Plan::documentId).toList(),
                List.of());
        Map<Long, Method> methods = new LinkedHashMap<>();
        plans.forEach(plan -> methods.put(plan.documentId(), plan.method()));
        return new Run(new ChangeResult(change.getId(), Status.APPLYING, method, methods), change.getId(), plans, null);
    }

    // 문서마다 따로 맞춘다. 하나가 실패해도 나머지는 맞추고, 실패한 문서가 있으면 MISMATCH로 남긴다
    private void sync(Run run) {
        Map<Long, Pushed> pushed = new HashMap<>();
        List<Long> broken = new ArrayList<>();
        for (Plan plan : run.plans()) {
            try {
                pushed.put(plan.documentId(), push(plan));
                markItems(run.changeId(), plan.documentId(), IndexStatus.DONE);
            } catch (RuntimeException e) {
                log.warn("색인 맞추기 실패. changeId={} documentId={}", run.changeId(), plan.documentId(), e);
                broken.add(plan.documentId());
                markItems(run.changeId(), plan.documentId(), IndexStatus.FAILED);
            }
        }
        transactionTemplate.executeWithoutResult(status -> {
            for (Plan plan : run.plans()) {
                Document document = documentRepository.findById(plan.documentId()).orElse(null);
                if (document == null || plan.method() != Method.REINDEX) {
                    continue;
                }
                Pushed result = pushed.get(plan.documentId());
                if (result == null) {
                    document.failProcessing(0, "색인 맞추기에 실패했어요. 다시 해 주세요.");
                } else {
                    document.completeProcessing(result.response().getChunks(), result.elapsedMs());
                    document.recordNotesLedgerMissing(result.response().getNotesLedgerMissing());
                }
            }
            DocumentChange change = changeRepository.findById(run.changeId()).orElseThrow();
            if (broken.isEmpty()) {
                change.markApplied();
            } else {
                change.markMismatch("색인을 맞추지 못한 문서 " + broken + ". 다시 해 주세요.");
            }
        });
    }

    private void failSyncProcessing(Run run) {
        transactionTemplate.executeWithoutResult(status -> run.plans().stream()
                .filter(plan -> plan.method() == Method.REINDEX)
                .forEach(plan -> documentRepository.findById(plan.documentId())
                        .ifPresent(document -> document.completeProcessing(document.getChunkCount(),
                                elapsedOf(document)))));
    }

    // ---- 되돌리기 도우미

    private void requireRevertible(DocumentChange change) {
        if (change.getStatus() != Status.APPLIED || NOT_REVERTIBLE.contains(change.getKind())) {
            throw new CustomException(ErrorCode.CHANGE_NOT_REVERTIBLE);
        }
        Long blocking = laterChange(change);
        if (blocking != null) {
            throw new CustomException(ErrorCode.CHANGE_NOT_LATEST, ErrorCode.CHANGE_NOT_LATEST.getMessage(),
                    Map.of("blockingChangeId", blocking));
        }
    }

    private Long laterChange(DocumentChange change) {
        return changeRepository.findLaterChange(change.getId(), Status.APPLIED, DocumentChange.Kind.INDEX_SYNC);
    }

    // 되돌릴 수 없는 까닭 코드. 되돌릴 수 있으면 null
    private String revertBlockedReason(DocumentChange change) {
        if (NOT_REVERTIBLE.contains(change.getKind())) {
            return "KIND_NOT_REVERTIBLE";
        }
        return switch (change.getStatus()) {
            case APPLYING -> "APPLYING";
            case REVERTED -> "ALREADY_REVERTED";
            case FAILED -> "FAILED";
            case MISMATCH -> "MISMATCH";
            case APPLIED -> laterChange(change) == null ? null : "NOT_LATEST";
        };
    }

    // 되돌리기로 검토 대기가 된 문서에 열린 검토가 없으면 새로 연다(5-4절). 되돌린 반영이 검토 반영이면 그 요청 본문(승인한
    // 초안, 곧 되돌린 반영의 뒤 값)을 새 검토의 초안으로 넣어, 묶음과 학년도와 주석을 처음부터 다시 고르지 않게 한다
    private void reopenReviews(DocumentChange revert) {
        String draftJson = changeRepository.findById(revert.getRevertsChangeId())
                .filter(reverted -> reverted.getKind() == DocumentChange.Kind.REVIEW)
                .map(DocumentChange::getRequestJson).orElse(null);
        itemRepository.findAllByChangeIdOrderByIdAsc(revert.getId()).stream()
                .filter(item -> item.getField() == Field.REVIEW_STATUS)
                .filter(item -> DocumentReviewStatus.PENDING.name().equals(item.getAfterValue()))
                .map(DocumentChangeItem::getDocumentId)
                .filter(id -> reviewRepository.findByDocumentIdAndState(id, DocumentReview.State.OPEN).isEmpty())
                .forEach(id -> {
                    DocumentReview review = DocumentReview.open(id, DocumentReview.Method.RULE);
                    if (draftJson != null) {
                        review.saveDraft(draftJson, review.getDraftVersion());
                    }
                    reviewRepository.save(review);
                });
    }

    // ---- 도우미

    private DocumentChangeResponse response(DocumentChange change, List<DocumentChangeItem> items) {
        String createdBy = userRepository.findById(change.getCreatedBy()).map(User::getUsername).orElse(null);
        String blocked = revertBlockedReason(change);
        return DocumentChangeResponse.of(change, items, createdBy, blocked == null, blocked, preview(change),
                notesLedgerMissing(items));
    }

    private void markItems(Long changeId, Long documentId, IndexStatus status) {
        transactionTemplate.executeWithoutResult(tx -> itemRepository.findAllByChangeIdOrderByIdAsc(changeId).stream()
                .filter(item -> item.getDocumentId().equals(documentId))
                .filter(item -> item.getIndexStatus() != IndexStatus.SKIPPED
                        && item.getIndexStatus() != IndexStatus.LEDGER_KEPT)
                .forEach(item -> item.markIndexStatus(status)));
    }

    private static long elapsedOf(Document document) {
        return document.getProcessingDurationMs() == null ? 0 : document.getProcessingDurationMs();
    }

    // 화면에 보여도 되는 이유. ErrorCode 문구와 AI 서버 422 이유는 그대로, 나머지는 내부 글을 숨긴다
    private static String reason(RuntimeException error) {
        return error instanceof CustomException ? error.getMessage() : UNEXPECTED;
    }

    private Map<String, Object> preview(DocumentChange change) {
        if (change.getPreviewJson() == null) {
            return null;
        }
        try {
            return JSON.readValue(change.getPreviewJson(), new TypeReference<>() {
            });
        } catch (JsonProcessingException e) {
            log.warn("반영 미리 보기 JSON을 읽지 못했습니다. changeId={}", change.getId(), e);
            return null;
        }
    }

    // 다시 색인한 문서(대장이나 검색 제외 항목이 있는 문서)의 못 넣은 대장 줄 수
    private Map<String, Integer> notesLedgerMissing(List<DocumentChangeItem> items) {
        List<Long> reindexed = items.stream().filter(item -> REINDEX_FIELDS.contains(item.getField()))
                .map(DocumentChangeItem::getDocumentId).distinct().toList();
        Map<String, Integer> missing = new LinkedHashMap<>();
        documentRepository.findAllById(reindexed).stream().filter(document -> document.getNotesLedgerMissing() != null)
                .forEach(document -> missing.put(String.valueOf(document.getId()), document.getNotesLedgerMissing()));
        return missing;
    }

    private static String write(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("반영 요청을 JSON으로 만들지 못했습니다.", e);
        }
    }

    // 칸 하나의 전후 값
    private record Diff(Field field, String before, String after) {
    }

    // 문서 하나의 방법과 PATCH로 보낼 칸
    private record Plan(Long documentId, Method method, boolean groupKey, boolean academicYear) {
    }

    // AI 서버에 넣은 결과. 메타데이터만 고쳤으면 response가 null
    private record Pushed(FastApiUploadResponse response, long elapsedMs) {
    }

    // 시작한 반영. 색인 맞추기면 command가 null
    private record Run(ChangeResult result, Long changeId, List<Plan> plans, ChangeCommand command) {
    }
}

package com.documind.documind.domain.document.check;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentProcessingStatus;
import com.documind.documind.domain.document.EditionFinder;
import com.documind.documind.domain.document.EditionFinder.Candidate;
import com.documind.documind.domain.document.change.DocumentChange;
import com.documind.documind.domain.document.change.DocumentChangeItem;
import com.documind.documind.domain.document.change.LedgerSnapshot;
import com.documind.documind.domain.document.review.DocumentReview;
import com.documind.documind.domain.document.review.ReviewCandidateService;
import com.documind.documind.domain.document.review.ReviewCandidates;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentChunkResponse;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse.Summary;
import com.documind.documind.global.infra.fastapi.FastApiGroupCandidatesResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 검사 여덟(#366, 명세 8절). 검사 기록을 RUNNING으로 남기고 검사 실행기에서 센 뒤 결과 JSON을 남긴다.
 *
 * <p>범위: DOCUMENT는 그 문서(묶음 단위 항목 1, 3, 6번은 그 문서의 묶음), GROUP은 묶음 문서, ALL은 살아 있는 문서 모두.
 * ALL의 6번(약한 구성원)은 문서마다 AI 호출이 많아 SKIPPED다. 해 탭은 답 화면과 같은 {@link EditionFinder}로 센다.</p>
 */
@Slf4j
@Service
public class CheckService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ALL_WEAK_SKIPPED = "전체 범위에서는 약한 구성원을 세지 않아요. 묶음 범위로 검사해 주세요.";
    private static final String NO_GROUP_SKIPPED = "이 문서는 묶음이 없어요.";
    private static final String AI_SKIPPED = "AI 서버에서 묶음 후보를 읽지 못했어요.";
    private static final String QUEUE_FULL = "검사를 기다리는 일이 많아 시작하지 못했어요. 잠시 뒤 다시 해 주세요.";
    // 색인 어긋남의 고침: 대장 넣기(corpus notes). DB에 대장이 없고 색인에만 있을 때
    private static final String NOTES_IMPORT = "NOTES_IMPORT";

    private final CheckRunRepository runRepository;
    private final CheckDataRepository dataRepository;
    private final FastApiClient fastApiClient;
    private final TransactionTemplate transactionTemplate;
    private final Executor executor;
    // 진행 중인 검사의 AI 서버 호출 수(검사 번호 → [끝난 수, 할 수])
    private final Map<Long, int[]> progress = new ConcurrentHashMap<>();

    /**
     * @param runRepository       검사 기록
     * @param dataRepository      검사가 읽는 값
     * @param fastApiClient       표 목록, 청크, 묶음 후보
     * @param transactionTemplate 단계마다 트랜잭션
     * @param executor            검사 실행기
     */
    public CheckService(CheckRunRepository runRepository, CheckDataRepository dataRepository,
                        FastApiClient fastApiClient, TransactionTemplate transactionTemplate,
                        @Qualifier("checkExecutor") Executor executor) {
        this.runRepository = runRepository;
        this.dataRepository = dataRepository;
        this.fastApiClient = fastApiClient;
        this.transactionTemplate = transactionTemplate;
        this.executor = executor;
    }

    /**
     * 검사를 시작한다. 세기는 뒤에서 한다({@link #find}로 결과를 본다).
     *
     * @param request 범위와 항목
     * @param userId  요청한 관리자(users.id)
     * @return 검사 번호와 상태(RUNNING)
     * @throws CustomException 문서가 없으면 DOCUMENT_NOT_FOUND, 묶음이 없으면 GROUP_NOT_FOUND
     */
    public Started start(CheckRequest request, Long userId) {
        Set<CheckItem> items = request.items() == null || request.items().isEmpty()
                ? EnumSet.allOf(CheckItem.class) : EnumSet.copyOf(request.items());
        String target = switch (request.scope()) {
            case DOCUMENT -> {
                dataRepository.findActive(request.documentId())
                        .orElseThrow(() -> new CustomException(ErrorCode.DOCUMENT_NOT_FOUND));
                yield String.valueOf(request.documentId());
            }
            case GROUP -> {
                String groupKey = request.groupKey().trim();
                if (dataRepository.findGroup(groupKey).isEmpty()) {
                    throw new CustomException(ErrorCode.GROUP_NOT_FOUND);
                }
                yield groupKey;
            }
            case ALL -> null;
        };
        CheckRun run = transactionTemplate.execute(status ->
                runRepository.save(CheckRun.start(request.scope(), target, write(items), userId)));
        progress.put(run.getId(), new int[]{0, 0});
        try {
            executor.execute(() -> run(run.getId(), request.scope(), target, items));
        } catch (RejectedExecutionException e) {
            log.warn("검사를 시작하지 못했습니다. checkId={}", run.getId(), e);
            progress.remove(run.getId());
            transactionTemplate.executeWithoutResult(status -> runRepository.findById(run.getId())
                    .ifPresent(CheckRun::fail));
            throw new CustomException(ErrorCode.FASTAPI_UNAVAILABLE, QUEUE_FULL);
        }
        return new Started(run.getId(), CheckRun.Status.RUNNING);
    }

    /**
     * 검사 하나의 결과.
     *
     * @param checkId 검사 번호
     * @return 결과(진행 중이면 진행과 빈 항목)
     * @throws CustomException 없으면 CHECK_NOT_FOUND
     */
    public CheckResponse find(Long checkId) {
        CheckRun run = runRepository.findById(checkId)
                .orElseThrow(() -> new CustomException(ErrorCode.CHECK_NOT_FOUND));
        int[] now = progress.get(checkId);
        CheckResponse.Progress shown = run.getStatus() == CheckRun.Status.RUNNING && now != null
                ? new CheckResponse.Progress(now[0], now[1]) : null;
        return new CheckResponse(run.getId(), run.getScope(), run.getTarget(), run.getStatus(), run.getCreatedAt(),
                run.getFinishedAt(), shown, readItems(run.getResultJson()));
    }

    // ---- 세기(검사 실행기)

    private void run(Long checkId, CheckRun.Scope scope, String target, Set<CheckItem> items) {
        try {
            List<CheckResponse.Item> result = count(checkId, scope, target, items);
            transactionTemplate.executeWithoutResult(status -> runRepository.findById(checkId)
                    .ifPresent(run -> run.finish(write(Map.of("items", result)))));
        } catch (RuntimeException e) {
            log.error("검사 중 예상하지 못한 오류. checkId={}", checkId, e);
            transactionTemplate.executeWithoutResult(status -> runRepository.findById(checkId)
                    .ifPresent(CheckRun::fail));
        } finally {
            progress.remove(checkId);
        }
    }

    private List<CheckResponse.Item> count(Long checkId, CheckRun.Scope scope, String target, Set<CheckItem> items) {
        Scope documents = transactionTemplate.execute(status -> scope(scope, target));
        boolean tabsNeeded = items.contains(CheckItem.SAME_YEAR_MULTI) || items.contains(CheckItem.TAB_TABLES);
        boolean weakNeeded = items.contains(CheckItem.WEAK_MEMBERS) && scope != CheckRun.Scope.ALL
                && documents.representative() != null;
        int[] counter = progress.computeIfAbsent(checkId, id -> new int[]{0, 0});
        counter[1] = (tabsNeeded ? documents.unit().size() : 0)
                + (items.contains(CheckItem.INDEX_MISMATCH) ? documents.own().size() : 0) + (weakNeeded ? 1 : 0);
        AtomicInteger done = new AtomicInteger();
        Runnable step = () -> counter[0] = done.incrementAndGet();

        Map<Long, List<Summary>> tables = new HashMap<>();
        List<TabRow> tabRows = tabsNeeded ? tabRows(documents.unit(), tables, step) : List.of();

        List<CheckResponse.Item> result = new ArrayList<>();
        for (CheckItem item : CheckItem.values()) {
            if (!items.contains(item)) {
                continue;
            }
            result.add(switch (item) {
                case SAME_YEAR_MULTI -> sameYearMulti(documents.unit(), tabRows);
                case YEAR_MISSING -> yearMissing(documents.own());
                case TAB_TABLES -> tabTables(tabRows);
                case NOTES_MISSING -> notesMissing(documents.own());
                case NOTES_CHANGED -> notesChanged(documents.own());
                case WEAK_MEMBERS -> weakMembers(scope, documents, step);
                case INDEX_MISMATCH -> indexMismatch(documents.own(), step);
                case DUPLICATE_CONTENT -> duplicateContent(documents.own());
            });
        }
        return result;
    }

    // 범위의 문서. own은 문서 단위 항목(2, 4, 5, 7, 8), unit은 묶음 단위 항목(1, 3, 6)이 센다
    private Scope scope(CheckRun.Scope scope, String target) {
        return switch (scope) {
            case ALL -> {
                List<Document> all = dataRepository.findAllActive();
                yield new Scope(all, all, null);
            }
            case GROUP -> {
                List<Document> group = dataRepository.findGroup(target);
                yield new Scope(group, group, representative(group));
            }
            case DOCUMENT -> {
                Document document = dataRepository.findActive(Long.valueOf(target))
                        .orElseThrow(() -> new CustomException(ErrorCode.DOCUMENT_NOT_FOUND));
                List<Document> unit = document.getGroupKey() == null ? List.of(document)
                        : dataRepository.findGroup(document.getGroupKey());
                yield new Scope(List.of(document), unit, document.getGroupKey() == null ? null : representative(unit));
            }
        };
    }

    // 묶음의 대표로 AI 묶음 후보를 부를 문서: 색인에 있는(처리 끝난) 문서 가운데 가장 최근 판
    private static Document representative(List<Document> group) {
        return group.stream().filter(document -> document.getProcessingStatus() == DocumentProcessingStatus.READY)
                .max(Comparator.comparing(Document::getAcademicYear,
                Comparator.nullsFirst(Comparator.naturalOrder())).thenComparing(Document::getId)).orElse(null);
    }

    // 표마다 해 탭 결과(1번과 3번이 함께 쓴다)
    private List<TabRow> tabRows(List<Document> unit, Map<Long, List<Summary>> cache, Runnable step) {
        List<Candidate> candidates = unit.stream().map(Candidate::of).toList();
        Function<Long, List<Summary>> tables = id -> cache.computeIfAbsent(id, key -> {
            try {
                FastApiDocumentTablesResponse response = fastApiClient.getDocumentTables(key);
                return response == null || response.tables() == null ? List.of() : response.tables();
            } catch (RuntimeException e) {
                log.warn("검사 표 목록을 읽지 못했습니다. documentId={}", key, e);
                return List.of();
            } finally {
                step.run();
            }
        });
        // 묶음마다 후보를 나눠 EditionFinder가 매번 모든 문서를 훑지 않게 한다
        Map<String, List<Candidate>> byGroup = candidates.stream().filter(c -> c.groupKey() != null)
                .collect(Collectors.groupingBy(Candidate::groupKey));
        List<TabRow> rows = new ArrayList<>();
        for (Candidate candidate : candidates) {
            List<Candidate> group = candidate.groupKey() == null ? List.of(candidate)
                    : byGroup.get(candidate.groupKey());
            for (Summary table : tables.apply(candidate.documentId())) {
                rows.add(new TabRow(candidate, table, EditionFinder.find(candidate, table.tableNumber(), group,
                        tables)));
            }
        }
        return rows;
    }

    // 1. 같은 해 여러 문서: 묶음마다 해 탭에 드는 문서가 둘 이상이고 대표가 없는 해
    private static CheckResponse.Item sameYearMulti(List<Document> unit, List<TabRow> tabRows) {
        Map<String, Map<Integer, List<Document>>> slots = new TreeMap<>();
        unit.stream().filter(document -> document.getGroupKey() != null && document.getAcademicYear() != null)
                .filter(document -> Candidate.of(document).inTabs())
                .forEach(document -> slots.computeIfAbsent(document.getGroupKey(), key -> new TreeMap<>())
                        .computeIfAbsent(document.getAcademicYear(), year -> new ArrayList<>()).add(document));
        List<Map<String, Object>> rows = new ArrayList<>();
        slots.forEach((groupKey, years) -> years.forEach((year, documents) -> {
            if (documents.size() < 2 || documents.stream().anyMatch(Document::isYearPrimary)) {
                return;
            }
            long losing = tabRows.stream().filter(row -> groupKey.equals(row.document().groupKey()))
                    .filter(row -> !row.result().hasTabs() && row.result().multiMatchYears().contains(year)).count();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("groupKey", groupKey);
            row.put("academicYear", year);
            row.put("documentIds", documents.stream().map(Document::getId).toList());
            row.put("primaryDocumentId", null);
            row.put("tablesLosingTab", losing);
            rows.add(row);
        }));
        return CheckResponse.Item.counted(CheckItem.SAME_YEAR_MULTI, rows.size(), rows, null);
    }

    // 2. 묶음이 있는데 학년도가 빈 문서. 열린 검토에 학년도 후보가 있으면 함께
    private CheckResponse.Item yearMissing(List<Document> own) {
        List<Document> missing = own.stream()
                .filter(document -> document.getGroupKey() != null && document.getAcademicYear() == null).toList();
        Map<Long, List<Integer>> candidates = new HashMap<>();
        if (!missing.isEmpty()) {
            transactionTemplate.executeWithoutResult(status -> dataRepository.findReviews(
                            missing.stream().map(Document::getId).toList(), DocumentReview.State.OPEN)
                    .forEach(review -> candidates.put(review.getDocumentId(), yearCandidates(review))));
        }
        List<Map<String, Object>> rows = missing.stream().map(document -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("documentId", document.getId());
            row.put("groupKey", document.getGroupKey());
            row.put("yearCandidates", candidates.getOrDefault(document.getId(), List.of()));
            return row;
        }).toList();
        return CheckResponse.Item.counted(CheckItem.YEAR_MISSING, rows.size(), rows, null);
    }

    private static List<Integer> yearCandidates(DocumentReview review) {
        if (review.getCandidatesJson() == null) {
            return List.of();
        }
        ReviewCandidates candidates = ReviewCandidates.read(review.getCandidatesJson());
        return candidates.year() == null ? List.of() : candidates.year().stream()
                .map(ReviewCandidates.YearCandidate::year).filter(Objects::nonNull).distinct().toList();
    }

    // 3. 해 탭이 뜨지 않는 표. 까닭 이름은 화면과 명세의 코드로 옮긴다
    private static CheckResponse.Item tabTables(List<TabRow> tabRows) {
        List<Map<String, Object>> rows = new ArrayList<>();
        int withTabs = 0;
        for (TabRow tab : tabRows) {
            if (tab.result().hasTabs()) {
                withTabs++;
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("documentId", tab.document().documentId());
            row.put("tableNumber", tab.table().tableNumber());
            row.put("title", tab.table().title());
            row.put("editions", tab.result().editions().size());
            row.put("reason", reasonCode(tab.result().reason()));
            rows.add(row);
        }
        Map<String, Integer> summary = new LinkedHashMap<>();
        summary.put("withTabs", withTabs);
        summary.put("withoutTabs", rows.size());
        return CheckResponse.Item.counted(CheckItem.TAB_TABLES, rows.size(), rows, summary);
    }

    private static String reasonCode(EditionFinder.Reason reason) {
        return switch (reason) {
            case YEAR_MISSING -> "NO_YEAR";
            case NO_OTHER_YEAR -> "NO_OTHER_YEAR_DOC";
            default -> reason.name();
        };
    }

    // 4. 원문에서 찾지 못한 대장 줄. count는 문서 수, 줄 합은 summary
    private static CheckResponse.Item notesMissing(List<Document> own) {
        List<Map<String, Object>> rows = own.stream()
                .filter(document -> document.getNotesLedgerMissing() != null && document.getNotesLedgerMissing() > 0)
                .map(document -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("documentId", document.getId());
                    row.put("missing", document.getNotesLedgerMissing());
                    return row;
                }).toList();
        int lines = rows.stream().mapToInt(row -> (Integer) row.get("missing")).sum();
        return CheckResponse.Item.counted(CheckItem.NOTES_MISSING, rows.size(), rows,
                rows.isEmpty() ? null : Map.of("lines", lines));
    }

    // 5. 문서마다 가장 최근에 반영된 대장 항목의 앞과 뒤 대장을 표마다 견준다
    private CheckResponse.Item notesChanged(List<Document> own) {
        if (own.isEmpty()) {
            return CheckResponse.Item.counted(CheckItem.NOTES_CHANGED, 0, List.of(), null);
        }
        Map<Long, DocumentChangeItem> latest = new LinkedHashMap<>();
        transactionTemplate.executeWithoutResult(status -> dataRepository.findLedgerItems(
                        own.stream().map(Document::getId).toList(), DocumentChangeItem.Field.NOTES_LEDGER,
                        DocumentChange.Status.APPLIED).stream()
                // 색인 맞추기는 앞뒤가 같은 항목을 남기므로 대장이 실제로 바뀐 항목만 본다
                .filter(item -> !Objects.equals(item.getBeforeValue(), item.getAfterValue()))
                .forEach(item -> latest.putIfAbsent(item.getDocumentId(), item)));
        List<Map<String, Object>> rows = new ArrayList<>();
        latest.values().stream().sorted(Comparator.comparing(DocumentChangeItem::getDocumentId)).forEach(item -> {
            Map<Integer, List<String>> before = lines(LedgerSnapshot.fromItemJson(item.getBeforeValue()));
            Map<Integer, List<String>> after = lines(LedgerSnapshot.fromItemJson(item.getAfterValue()));
            Set<Integer> numbers = new TreeSet<>(before.keySet());
            numbers.addAll(after.keySet());
            for (Integer number : numbers) {
                List<String> was = before.getOrDefault(number, List.of());
                List<String> now = after.getOrDefault(number, List.of());
                int added = difference(now, was);
                int removed = difference(was, now);
                if (added + removed > 0) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("documentId", item.getDocumentId());
                    row.put("tableNumber", number);
                    row.put("added", added);
                    row.put("removed", removed);
                    row.put("changeId", item.getChangeId());
                    rows.add(row);
                }
            }
        });
        return CheckResponse.Item.counted(CheckItem.NOTES_CHANGED, rows.size(), rows, null);
    }

    // 표 번호마다 「쪽:글」 줄(쪽이 바뀐 줄도 바뀐 것으로 센다)
    private static Map<Integer, List<String>> lines(LedgerSnapshot ledger) {
        Map<Integer, List<String>> lines = new TreeMap<>();
        if (ledger != null) {
            ledger.lines().forEach(line -> lines.computeIfAbsent(line.tableNumber(), n -> new ArrayList<>())
                    .add(line.side() + ":" + line.text()));
        }
        return lines;
    }

    // a에 있고 b에 없는 줄 수(같은 줄이 여럿이면 그 수만큼)
    private static int difference(List<String> a, List<String> b) {
        List<String> rest = new ArrayList<>(b);
        int count = 0;
        for (String line : a) {
            if (!rest.remove(line)) {
                count++;
            }
        }
        return count;
    }

    // 6. 약한 구성원: 묶음의 가장 최근 판 하나로 AI 묶음 후보를 불러 weak를 옮긴다. 전체 범위는 세지 않는다
    private CheckResponse.Item weakMembers(CheckRun.Scope scope, Scope documents, Runnable step) {
        if (scope == CheckRun.Scope.ALL) {
            return CheckResponse.Item.skipped(CheckItem.WEAK_MEMBERS, ALL_WEAK_SKIPPED);
        }
        Document representative = documents.representative();
        if (representative == null) {
            return CheckResponse.Item.skipped(CheckItem.WEAK_MEMBERS, NO_GROUP_SKIPPED);
        }
        FastApiGroupCandidatesResponse found;
        try {
            List<Document> catalog = transactionTemplate.execute(status -> dataRepository.findAllActive());
            found = fastApiClient.findGroupCandidates(representative.getId(), catalog.stream()
                    .filter(document -> document.getId().equals(representative.getId())
                            || Candidate.of(document).inTabs())
                    .map(ReviewCandidateService::entry).toList());
        } catch (RuntimeException e) {
            log.warn("검사 묶음 후보를 읽지 못했습니다. documentId={}", representative.getId(), e);
            return CheckResponse.Item.skipped(CheckItem.WEAK_MEMBERS, AI_SKIPPED);
        } finally {
            step.run();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        if (found != null && found.weak() != null) {
            for (FastApiGroupCandidatesResponse.Weak weak : found.weak()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("documentId", number(weak.documentId()));
                row.put("groupKey", representative.getGroupKey());
                row.put("reason", weak.reason());
                row.put("bestTitleSimilarity", weak.bestTitleSimilarity());
                row.put("closestDocumentId", number(weak.closest()));
                rows.add(row);
            }
        }
        return CheckResponse.Item.counted(CheckItem.WEAK_MEMBERS, rows.size(), rows, null);
    }

    // 7. DB와 색인 메타데이터: 문서마다 청크 메타데이터의 값 모음을 DB 값과 견준다. 청크가 없으면 색인에 없음
    private CheckResponse.Item indexMismatch(List<Document> own, Runnable step) {
        Set<Long> ledgers = new TreeSet<>();
        if (!own.isEmpty()) {
            transactionTemplate.executeWithoutResult(status -> ledgers.addAll(
                    dataRepository.findLedgerDocumentIds(own.stream().map(Document::getId).toList())));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        Set<Long> broken = new TreeSet<>();
        for (Document document : own) {
            List<FastApiDocumentChunkResponse> chunks;
            try {
                chunks = fastApiClient.listDocumentChunks(document.getId());
            } catch (RuntimeException e) {
                log.warn("검사 청크를 읽지 못했습니다. documentId={}", document.getId(), e);
                chunks = null;
            } finally {
                step.run();
            }
            if (chunks == null || chunks.isEmpty()) {
                rows.add(mismatch(document.getId(), "INDEX_MISSING", null, List.of()));
                broken.add(document.getId());
                continue;
            }
            compare(document.getId(), "GROUP_KEY", document.getGroupKey(), values(chunks, "group_key"), rows, broken);
            compare(document.getId(), "ACADEMIC_YEAR", document.getAcademicYear() == null ? null
                    : String.valueOf(document.getAcademicYear()), values(chunks, "academic_year"), rows, broken);
            compare(document.getId(), "SEARCH_EXCLUDED", String.valueOf(document.isSearchExcluded()),
                    flags(chunks, "search_excluded"), rows, broken);
            // 대장으로 주석을 정한 문서는 표 조각에만 표시가 붙으므로 「하나라도 참」인지로 견준다
            boolean indexed = flags(chunks, "notes_reviewed").contains("true");
            boolean stored = ledgers.contains(document.getId());
            if (indexed != stored) {
                // DB에 대장이 없고 색인에만 있으면 색인 맞추기가 그 대장을 지우므로 대장 넣기를 고침으로 낸다
                Map<String, Object> row = mismatch(document.getId(), "NOTES_REVIEWED", String.valueOf(stored),
                        List.of(String.valueOf(indexed)));
                if (indexed) {
                    row.put("fix", NOTES_IMPORT);
                }
                rows.add(row);
                broken.add(document.getId());
            }
        }
        return CheckResponse.Item.counted(CheckItem.INDEX_MISMATCH, broken.size(), rows, null);
    }

    private static void compare(Long documentId, String field, String db, List<String> index,
                                List<Map<String, Object>> rows, Set<Long> broken) {
        List<String> expected = db == null ? List.of() : List.of(db);
        if (!index.equals(expected)) {
            rows.add(mismatch(documentId, field, db, index));
            broken.add(documentId);
        }
    }

    // 청크 메타데이터 한 칸의 값 모음(없는 칸은 빼고, 글자로, 차례대로)
    private static List<String> values(List<FastApiDocumentChunkResponse> chunks, String key) {
        return chunks.stream().map(chunk -> chunk.getMetadata() == null ? null : chunk.getMetadata().get(key))
                .filter(Objects::nonNull).map(CheckService::text).filter(value -> !value.isBlank())
                .collect(Collectors.toCollection(TreeSet::new)).stream().toList();
    }

    // 참일 때만 싣는 칸(없으면 거짓)의 값 모음
    private static List<String> flags(List<FastApiDocumentChunkResponse> chunks, String key) {
        return chunks.stream().map(chunk -> chunk.getMetadata() == null ? null : chunk.getMetadata().get(key))
                .map(value -> String.valueOf(Boolean.TRUE.equals(value) || "true".equals(String.valueOf(value))))
                .collect(Collectors.toCollection(TreeSet::new)).stream().toList();
    }

    // 정수로 읽은 학년도가 2026.0처럼 보이지 않게 숫자는 정수 글자로
    private static String text(Object value) {
        if (value instanceof Number number && number.doubleValue() == Math.rint(number.doubleValue())) {
            return String.valueOf(number.longValue());
        }
        return String.valueOf(value).trim();
    }

    private static Map<String, Object> mismatch(Long documentId, String field, String db, List<String> index) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("documentId", documentId);
        row.put("field", field);
        row.put("db", db);
        row.put("index", index);
        row.put("fix", "INDEX_SYNC");
        return row;
    }

    // 8. 내용 해시가 같은 살아 있는 문서
    private static CheckResponse.Item duplicateContent(List<Document> own) {
        Map<String, List<Long>> bySha = new TreeMap<>();
        own.stream().filter(document -> document.getContentSha256() != null)
                .forEach(document -> bySha.computeIfAbsent(document.getContentSha256(), key -> new ArrayList<>())
                        .add(document.getId()));
        List<Map<String, Object>> rows = new ArrayList<>();
        bySha.forEach((sha, ids) -> {
            if (ids.size() > 1) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("contentSha256", sha.substring(0, Math.min(12, sha.length())));
                row.put("documentIds", ids);
                rows.add(row);
            }
        });
        return CheckResponse.Item.counted(CheckItem.DUPLICATE_CONTENT, rows.size(), rows, null);
    }

    // ---- 도우미

    private static Long number(String value) {
        try {
            return value == null ? null : Long.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static List<CheckResponse.Item> readItems(String resultJson) {
        if (resultJson == null) {
            return List.of();
        }
        try {
            Map<String, List<CheckResponse.Item>> result = JSON.readValue(resultJson, new TypeReference<>() {
            });
            return result.getOrDefault("items", List.of());
        } catch (JsonProcessingException e) {
            log.warn("검사 결과 JSON을 읽지 못했습니다.", e);
            return List.of();
        }
    }

    private static String write(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("검사 값을 JSON으로 만들지 못했습니다.", e);
        }
    }

    /**
     * 시작한 검사.
     *
     * @param checkId 검사 번호
     * @param status  지금 상태
     */
    public record Started(Long checkId, CheckRun.Status status) {
    }

    // 범위의 문서: own(문서 단위 항목), unit(묶음 단위 항목), 묶음 후보를 부를 대표
    private record Scope(List<Document> own, List<Document> unit, Document representative) {
    }

    // 표 하나의 해 탭 결과
    private record TabRow(Candidate document, Summary table, EditionFinder.Result result) {
    }
}

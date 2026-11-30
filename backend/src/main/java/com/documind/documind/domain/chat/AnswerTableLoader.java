package com.documind.documind.domain.chat;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTableResponse;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 보여 줄 표({@link TableRef})의 전체를 AI 서버에서 조회한다.
 *
 * <p>같은 종류 문서의 다른 해 판에 같은 표가 있으면(#299) 질문에 적힌 해의 판, 없으면 가장 최근 판을 보인다. 판이 하나면
 * 인용한 표를 그대로 보인다. 조회가 실패해도 예외를 던지지 않는다. 그 표만 빼고 이유를 남긴다. 표 글은 대화 기록에 저장하지
 * 않고 기록을 다시 열 때 다시 조회한다(참고한 문서를 문서 대장에서 다시 만드는 것과 같다, ADR-0051 결정 3).</p>
 */
@Slf4j
@Component
public class AnswerTableLoader {

    /** 조회 호출이 실패한 표의 이유. 나머지 이유(table_not_found, load_failed)는 AI 서버가 준 값이다. */
    static final String REQUEST_FAILED = "request_failed";
    /** 줄이 없는 표가 온 이유. */
    static final String EMPTY_TABLE = "empty_table";
    /** 표가 든 문서를 그사이 지운 이유. */
    static final String DOCUMENT_DELETED = "document_deleted";

    // AI 서버가 꺼졌거나 느린 오류. 같은 묶음의 남은 표도 실패할 것이므로 더 부르지 않는다
    private static final Set<ErrorCode> SERVER_DOWN = EnumSet.of(
            ErrorCode.FASTAPI_CONNECTION_FAILED, ErrorCode.FASTAPI_TIMEOUT, ErrorCode.FASTAPI_UNAVAILABLE);
    // 질문에 글자로 적힌 해('2025학년도', '2025년'). '작년' 같은 말은 풀지 않는다
    private static final Pattern QUESTION_YEAR = Pattern.compile("(20\\d{2})\\s*(?:학년도|년)");

    private final FastApiClient fastApiClient;
    private final DocumentRepository documentRepository;
    private final int maxTables;
    private final Executor executor;

    /**
     * @param fastApiClient      AI 서버 클라이언트
     * @param documentRepository 표가 든 문서와 같은 묶음의 다른 해 문서를 읽는다
     * @param maxTables          답 하나에 붙이는 표의 최대 개수. 0이면 붙이지 않는다
     */
    @Autowired
    public AnswerTableLoader(FastApiClient fastApiClient, DocumentRepository documentRepository,
                             @Value("${chat.answer.max-tables}") int maxTables) {
        this(fastApiClient, documentRepository, maxTables, Schedulers.boundedElastic()::schedule);
    }

    AnswerTableLoader(FastApiClient fastApiClient, DocumentRepository documentRepository, int maxTables,
                      Executor executor) {
        this.fastApiClient = fastApiClient;
        this.documentRepository = documentRepository;
        this.maxTables = maxTables;
        this.executor = executor;
    }

    /**
     * 답 하나의 표를 조회한다. 응답을 기다리므로 막혀도 되는 스레드에서 부른다.
     *
     * @param refs     보여 줄 표
     * @param question 사용자 질문. 처음 보일 해를 고른다
     * @return 조회 결과
     */
    public AnswerTables load(List<TableRef> refs, String question) {
        return newBatch().load(refs, question);
    }

    /**
     * 답 하나의 표를 다른 스레드에서 조회하고 결과를 넘긴다. 보여 줄 표가 없으면 부른 스레드에서 바로 넘긴다.
     *
     * <p>스트리밍 콜백은 Netty 이벤트 루프에서 돌아 응답을 기다릴 수 없다(reactor가 예외를 던진다).</p>
     *
     * @param refs     보여 줄 표
     * @param question 사용자 질문
     * @param consumer 결과를 받는다. 한 번만 불린다
     */
    public void loadAsync(List<TableRef> refs, String question, Consumer<AnswerTables> consumer) {
        if (refs.isEmpty()) {
            consumer.accept(AnswerTables.EMPTY);
            return;
        }
        try {
            executor.execute(() -> consumer.accept(load(refs, question)));
        } catch (RejectedExecutionException e) {
            log.warn("표 조회를 시작하지 못해 표 없이 답합니다. refs={}", refs, e);
            consumer.accept(new AnswerTables(List.of(),
                    refs.stream().map(ref -> failed(ref, REQUEST_FAILED)).toList(), Map.of()));
        }
    }

    /**
     * 답 하나의 표 가운데 하나(다른 해 판 포함)를 조회한다. 그 답에서 고를 수 없는 표는 주지 않는다.
     *
     * @param refs      그 답의 보여 줄 표
     * @param requested 사용자가 고른 판
     * @return 표. 그 답에서 고를 수 없는 표면 비어 있다
     * @throws CustomException 고를 수 있는 표인데 지금 줄 수 없으면 FASTAPI_QUERY_FAILED
     */
    public Optional<AnswerTable> loadEdition(List<TableRef> refs, TableRef requested) {
        Batch batch = newBatch();
        for (TableRef ref : refs) {
            List<TableEdition> editions = batch.editionsOf(ref);
            boolean selectable = ref.equals(requested)
                    || editions.stream().anyMatch(edition -> edition.ref().equals(requested));
            if (selectable) {
                AnswerTable table = batch.fetch(requested, editions).table();
                if (table == null) {
                    throw new CustomException(ErrorCode.FASTAPI_QUERY_FAILED);
                }
                return Optional.of(table);
            }
        }
        return Optional.empty();
    }

    /**
     * 답 여러 개(대화 기록)의 표를 함께 조회할 묶음을 만든다. 같은 표는 한 번만 부르고, AI 서버가 꺼져 있으면 남은 표를 부르지 않는다.
     *
     * @return 한 요청 안에서만 쓰는 조회 묶음
     */
    public Batch newBatch() {
        return new Batch();
    }

    private static AnswerTables.Lookup failed(TableRef ref, String reason) {
        return new AnswerTables.Lookup(ref.documentId(), ref.tableNumber(), null, reason);
    }

    // 처음 보일 판: 질문에 적힌 해의 판, 없으면 가장 최근 판(목록의 첫째)
    private static TableRef firstShown(List<TableEdition> editions, String question) {
        Matcher years = QUESTION_YEAR.matcher(question == null ? "" : question);
        while (years.find()) {
            int year = Integer.parseInt(years.group(1));
            Optional<TableEdition> asked = editions.stream().filter(edition -> edition.academicYear() == year).findFirst();
            if (asked.isPresent()) {
                return asked.get().ref();
            }
        }
        return editions.get(0).ref();
    }

    /**
     * 조회 묶음. 스레드 하나에서만 쓴다.
     */
    public class Batch {

        private final Map<TableRef, Result> results = new HashMap<>();
        private final Map<TableRef, List<TableEdition>> editionsByRef = new HashMap<>();
        private final Map<Long, List<FastApiDocumentTablesResponse.Summary>> tablesByDocument = new HashMap<>();
        private final Map<Long, Optional<Document>> documents = new HashMap<>();
        private boolean serverDown;

        /**
         * 답 하나의 표를 조회한다. 같은 표의 여러 해 판을 인용했으면 하나만 보인다.
         *
         * @param refs     보여 줄 표(인용한 순서)
         * @param question 사용자 질문
         * @return 조회 결과
         */
        public AnswerTables load(List<TableRef> refs, String question) {
            List<AnswerTable> tables = new ArrayList<>();
            List<AnswerTables.Lookup> lookups = new ArrayList<>();
            Map<Long, Long> shownDocuments = new LinkedHashMap<>();
            List<TableRef> tried = new ArrayList<>();
            int slots = 0;
            for (TableRef ref : maxTables > 0 ? refs : List.<TableRef>of()) {
                List<TableEdition> editions = editionsOf(ref);
                TableRef target = editions.isEmpty() ? ref : firstShown(editions, question);
                // 같은 표의 다른 해 판을 이미 보였으면 참고한 문서만 맞춘다. 최대 개수를 채운 뒤에도 본다
                if (tried.contains(target)) {
                    markShown(shownDocuments, ref, target, tables);
                    continue;
                }
                if (slots >= maxTables) {
                    continue;
                }
                slots++;
                tried.add(target);
                Result result = fetch(target, editions);
                if (result.table() == null && !target.equals(ref)) {
                    // 고른 해의 표를 못 받으면 인용한 해의 표를 보인다
                    lookups.add(failed(target, result.reason()));
                    target = ref;
                    result = fetch(ref, editions);
                }
                tried.add(target);
                if (result.table() == null) {
                    lookups.add(failed(target, result.reason()));
                    continue;
                }
                tables.add(result.table());
                lookups.add(new AnswerTables.Lookup(target.documentId(), target.tableNumber(), result.table().title(), null));
                markShown(shownDocuments, ref, target, tables);
            }
            return new AnswerTables(List.copyOf(tables), List.copyOf(lookups), Map.copyOf(shownDocuments));
        }

        private void markShown(Map<Long, Long> shownDocuments, TableRef ref, TableRef target, List<AnswerTable> tables) {
            boolean attached = tables.stream().anyMatch(table -> table.documentId().equals(target.documentId())
                    && table.tableNumber() == target.tableNumber());
            if (attached && !ref.documentId().equals(target.documentId())) {
                shownDocuments.putIfAbsent(ref.documentId(), target.documentId());
            }
        }

        // 같은 표의 해마다의 판(최근 해 먼저). 다른 해 판이 없거나 확인하지 못했으면 빈 목록
        List<TableEdition> editionsOf(TableRef ref) {
            List<TableEdition> known = editionsByRef.get(ref);
            if (known != null) {
                return known;
            }
            List<TableEdition> editions = findEditions(ref);
            editionsByRef.put(ref, editions);
            // 찾은 판을 인용해도 같은 목록을 쓴다(짝짓기는 서로 첫째라 방향이 없다)
            editions.forEach(edition -> editionsByRef.putIfAbsent(edition.ref(), editions));
            return editions;
        }

        private List<TableEdition> findEditions(TableRef ref) {
            Document document = document(ref.documentId()).orElse(null);
            if (document == null || document.getGroupKey() == null || document.getAcademicYear() == null) {
                return List.of();
            }
            List<Document> others = documentRepository
                    .findAllByGroupKeyAndIsActiveTrueAndAcademicYearNotNullOrderByAcademicYearDescIdAsc(document.getGroupKey())
                    .stream().filter(other -> !other.getAcademicYear().equals(document.getAcademicYear())).toList();
            if (others.isEmpty()) {
                return List.of();
            }
            List<FastApiDocumentTablesResponse.Summary> mine = tablesOf(document.getId());
            Map<Integer, List<TableEdition>> byYear = new HashMap<>();
            byYear.put(document.getAcademicYear(),
                    List.of(new TableEdition(document.getAcademicYear(), ref.documentId(), ref.tableNumber())));
            for (Document other : others) {
                documents.put(other.getId(), Optional.of(other));
                TableMatcher.match(mine, ref.tableNumber(), tablesOf(other.getId()))
                        .ifPresent(number -> byYear.computeIfAbsent(other.getAcademicYear(), year -> new ArrayList<>())
                                .add(new TableEdition(other.getAcademicYear(), other.getId(), number)));
            }
            // 한 해에 짝이 둘 이상이면 어느 것인지 정하지 못하므로 그 해를 뺀다
            List<TableEdition> editions = byYear.values().stream().filter(found -> found.size() == 1)
                    .map(found -> found.get(0))
                    .sorted(Comparator.comparingInt(TableEdition::academicYear).reversed()).toList();
            return editions.size() < 2 ? List.of() : editions;
        }

        private List<FastApiDocumentTablesResponse.Summary> tablesOf(Long documentId) {
            return tablesByDocument.computeIfAbsent(documentId, this::fetchTables);
        }

        private List<FastApiDocumentTablesResponse.Summary> fetchTables(Long documentId) {
            if (serverDown) {
                return List.of();
            }
            try {
                FastApiDocumentTablesResponse response = fastApiClient.getDocumentTables(documentId);
                if (response.reason() != null) {
                    log.warn("표 목록을 읽지 못해 다른 해 판에서 뺍니다. documentId={} reason={}", documentId, response.reason());
                }
                return response.tables() == null ? List.of() : response.tables();
            } catch (RuntimeException e) {
                markServerDown(e);
                log.warn("표 목록 조회 실패. 다른 해 판에서 뺍니다. documentId={}", documentId, e);
                return List.of();
            }
        }

        private Result fetch(TableRef ref, List<TableEdition> editions) {
            return results.computeIfAbsent(ref, key -> request(key, editions));
        }

        private Result request(TableRef ref, List<TableEdition> editions) {
            Document document = document(ref.documentId()).orElse(null);
            if (document == null) {
                return new Result(null, DOCUMENT_DELETED);
            }
            if (serverDown) {
                return new Result(null, REQUEST_FAILED);
            }
            try {
                FastApiDocumentTableResponse response = fastApiClient.getDocumentTable(ref.documentId(), ref.tableNumber());
                if (response.table() == null) {
                    log.warn("답에 붙일 표가 없습니다. documentId={} tableNumber={} reason={}",
                            ref.documentId(), ref.tableNumber(), response.reason());
                    return new Result(null, response.reason());
                }
                AnswerTable table = AnswerTable.of(ref, response.table(), ScreenAnswerMaker.toReference(document), editions);
                return table.lines().isEmpty() ? new Result(null, EMPTY_TABLE) : new Result(table, null);
            } catch (RuntimeException e) {
                markServerDown(e);
                log.warn("표 조회 실패. 표 없이 답합니다. documentId={} tableNumber={}",
                        ref.documentId(), ref.tableNumber(), e);
                return new Result(null, REQUEST_FAILED);
            }
        }

        private void markServerDown(RuntimeException e) {
            serverDown = serverDown || e instanceof CustomException failure && SERVER_DOWN.contains(failure.getErrorCode());
        }

        private Optional<Document> document(Long documentId) {
            return documents.computeIfAbsent(documentId, documentRepository::findByIdAndIsActiveTrue);
        }
    }

    // 표와 이유 가운데 하나만 있다
    private record Result(AnswerTable table, String reason) {
    }
}

package com.documind.documind.domain.chat;

import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTableResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * 보여 줄 표({@link TableRef})의 전체를 AI 서버에서 조회한다.
 *
 * <p>조회가 실패해도 예외를 던지지 않는다. 그 표만 빼고 이유를 남긴다. 표 글은 대화 기록에 저장하지 않고 기록을 다시 열 때
 * 다시 조회한다(참고한 문서를 문서 대장에서 다시 만드는 것과 같다, ADR-0051 결정 3).</p>
 */
@Slf4j
@Component
public class AnswerTableLoader {

    /** 조회 호출이 실패한 표의 이유. 나머지 이유(table_not_found, load_failed)는 AI 서버가 준 값이다. */
    static final String REQUEST_FAILED = "request_failed";
    /** 줄이 없는 표가 온 이유. */
    static final String EMPTY_TABLE = "empty_table";

    // AI 서버가 꺼졌거나 느린 오류. 같은 묶음의 남은 표도 실패할 것이므로 더 부르지 않는다
    private static final Set<ErrorCode> SERVER_DOWN = EnumSet.of(
            ErrorCode.FASTAPI_CONNECTION_FAILED, ErrorCode.FASTAPI_TIMEOUT, ErrorCode.FASTAPI_UNAVAILABLE);

    private final FastApiClient fastApiClient;
    private final Executor executor;

    /**
     * @param fastApiClient AI 서버 클라이언트
     */
    @Autowired
    public AnswerTableLoader(FastApiClient fastApiClient) {
        this(fastApiClient, Schedulers.boundedElastic()::schedule);
    }

    AnswerTableLoader(FastApiClient fastApiClient, Executor executor) {
        this.fastApiClient = fastApiClient;
        this.executor = executor;
    }

    /**
     * 답 하나의 표를 조회한다. 응답을 기다리므로 막혀도 되는 스레드에서 부른다.
     *
     * @param refs 보여 줄 표
     * @return 조회 결과
     */
    public AnswerTables load(List<TableRef> refs) {
        return newBatch().load(refs);
    }

    /**
     * 답 하나의 표를 다른 스레드에서 조회하고 결과를 넘긴다. 보여 줄 표가 없으면 부른 스레드에서 바로 넘긴다.
     *
     * <p>스트리밍 콜백은 Netty 이벤트 루프에서 돌아 응답을 기다릴 수 없다(reactor가 예외를 던진다).</p>
     *
     * @param refs     보여 줄 표
     * @param consumer 결과를 받는다. 한 번만 불린다
     */
    public void loadAsync(List<TableRef> refs, Consumer<AnswerTables> consumer) {
        if (refs.isEmpty()) {
            consumer.accept(AnswerTables.EMPTY);
            return;
        }
        try {
            executor.execute(() -> consumer.accept(load(refs)));
        } catch (RejectedExecutionException e) {
            log.warn("표 조회를 시작하지 못해 표 없이 답합니다. refs={}", refs, e);
            consumer.accept(new AnswerTables(List.of(), refs.stream().map(ref -> failed(ref, REQUEST_FAILED)).toList()));
        }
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

    /**
     * 조회 묶음. 스레드 하나에서만 쓴다.
     */
    public class Batch {

        private final Map<TableRef, Result> results = new HashMap<>();
        private boolean serverDown;

        /**
         * 답 하나의 표를 조회한다.
         *
         * @param refs 보여 줄 표
         * @return 조회 결과
         */
        public AnswerTables load(List<TableRef> refs) {
            List<AnswerTable> tables = new ArrayList<>();
            List<AnswerTables.Lookup> lookups = new ArrayList<>();
            for (TableRef ref : refs) {
                Result result = results.computeIfAbsent(ref, this::fetch);
                if (result.table() == null) {
                    lookups.add(failed(ref, result.reason()));
                    continue;
                }
                tables.add(result.table());
                lookups.add(new AnswerTables.Lookup(ref.documentId(), ref.tableNumber(), result.table().title(), null));
            }
            return new AnswerTables(List.copyOf(tables), List.copyOf(lookups));
        }

        private Result fetch(TableRef ref) {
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
                AnswerTable table = AnswerTable.of(response.table(), ref.documentTitle());
                return table.lines().isEmpty() ? new Result(null, EMPTY_TABLE) : new Result(table, null);
            } catch (RuntimeException e) {
                serverDown = e instanceof CustomException failure && SERVER_DOWN.contains(failure.getErrorCode());
                log.warn("표 조회 실패. 표 없이 답합니다. documentId={} tableNumber={}",
                        ref.documentId(), ref.tableNumber(), e);
                return new Result(null, REQUEST_FAILED);
            }
        }
    }

    // 표와 이유 가운데 하나만 있다
    private record Result(AnswerTable table, String reason) {
    }
}

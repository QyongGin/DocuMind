package com.documind.documind.domain.chat;

import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTableResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 답에 붙일 표 조회 단위 테스트. 데이터는 지어낸 학교(가나대학)다.
 */
class AnswerTableLoaderTest {

    private static final List<String> HEADER = List.of("|계열|등록금|", "|---|---|");
    private static final List<String> LINES = List.of("|계열|등록금|", "|---|---|", "|공학|380만원|");
    private static final TableRef FEE = new TableRef(51L, 1, "가나대학 등록금 안내");
    private static final TableRef QUOTA = new TableRef(52L, 3, "가나대학 모집요강");

    private final FastApiClient fastApiClient = mock(FastApiClient.class);
    private final AnswerTableLoader loader = new AnswerTableLoader(fastApiClient);

    @Test
    @DisplayName("조회한 표를 화면용 표로 바꾼다: 제목에 학년도, 문서 제목, 줄, 주석")
    void loadsTables() {
        when(fastApiClient.getDocumentTable(51L, 1)).thenReturn(response("Ⅰ. 등록금 > 1. 계열별 등록금", 2027));

        AnswerTables tables = loader.load(List.of(FEE));

        assertEquals(List.of(new AnswerTable("2027학년도 계열별 등록금", "가나대학 등록금 안내", 2027, "raw", HEADER, LINES,
                List.of("※ 입학금 별도"))), tables.tables());
        assertEquals(List.of(new AnswerTables.Lookup(51L, 1, "2027학년도 계열별 등록금", null)), tables.lookups());
    }

    @Test
    @DisplayName("표 제목: 섹션 경로의 끝 제목에서 차례 번호를 떼고, 학년도가 없을 때만 앞에 붙이고, 제목이 없으면 문서 제목을 쓴다")
    void tableTitles() {
        assertEquals("2026학년도 지원/성적현황", AnswerTable.titleOf("입시 결과 > 가. 지원/성적현황", "모집요강", 2026));
        assertEquals("2026학년도 수시 모집 결과", AnswerTable.titleOf("2026학년도 수시 모집 결과", "모집요강", 2026));
        assertEquals("2026학년도 모집요강", AnswerTable.titleOf("", "모집요강", 2026));
        assertEquals("모집요강", AnswerTable.titleOf(null, "모집요강", null));
        assertEquals("2026학년도 모집요강", AnswerTable.titleOf("Ⅰ. 개요 > 2. ", "모집요강", 2026));
        // 차례 번호처럼 보여도 값의 일부면 떼지 않는다
        assertEquals("3.5점 이상 기준", AnswerTable.titleOf("3.5점 이상 기준", "장학 안내", null));
    }

    @Test
    @DisplayName("표가 없으면 AI 서버가 준 이유를, 줄이 없으면 빈 표라고 남기고 나머지 표는 붙인다")
    void missingTablesKeepReason() {
        when(fastApiClient.getDocumentTable(51L, 1))
                .thenReturn(new FastApiDocumentTableResponse(51L, 1, null, "table_not_found"));
        when(fastApiClient.getDocumentTable(52L, 3)).thenReturn(response("모집 인원", 2027));
        when(fastApiClient.getDocumentTable(53L, 1)).thenReturn(new FastApiDocumentTableResponse(53L, 1,
                new FastApiDocumentTableResponse.Table("빈 표", 2027, "raw", null, null, null), null));

        AnswerTables tables = loader.load(List.of(FEE, QUOTA, new TableRef(53L, 1, "빈 문서")));

        assertEquals(List.of("2027학년도 모집 인원"), tables.tables().stream().map(AnswerTable::title).toList());
        assertEquals(Arrays.asList("table_not_found", null, "empty_table"),
                tables.lookups().stream().map(AnswerTables.Lookup::reason).toList());
    }

    @Test
    @DisplayName("표 하나의 조회가 실패하면 그 표만 빼고, AI 서버가 꺼졌으면 남은 표를 부르지 않는다")
    void failuresNeverThrow() {
        when(fastApiClient.getDocumentTable(51L, 1)).thenThrow(new CustomException(ErrorCode.FASTAPI_QUERY_FAILED));
        when(fastApiClient.getDocumentTable(52L, 3)).thenReturn(response("모집 인원", 2027));

        assertEquals(1, loader.load(List.of(FEE, QUOTA)).tables().size());

        FastApiClient down = mock(FastApiClient.class);
        when(down.getDocumentTable(any(), anyInt())).thenThrow(new CustomException(ErrorCode.FASTAPI_CONNECTION_FAILED));
        AnswerTableLoader.Batch batch = new AnswerTableLoader(down).newBatch();

        assertEquals(List.of("request_failed"), batch.load(List.of(FEE)).lookups().stream().map(AnswerTables.Lookup::reason).toList());
        assertEquals(List.of("request_failed"), batch.load(List.of(QUOTA)).lookups().stream().map(AnswerTables.Lookup::reason).toList());
        verify(down, times(1)).getDocumentTable(any(), anyInt());
    }

    @Test
    @DisplayName("한 묶음에서 같은 표는 한 번만 부른다")
    void batchCallsOncePerTable() {
        when(fastApiClient.getDocumentTable(51L, 1)).thenReturn(response("등록금", 2027));
        AnswerTableLoader.Batch batch = loader.newBatch();

        assertEquals(1, batch.load(List.of(FEE)).tables().size());
        assertEquals(1, batch.load(List.of(FEE)).tables().size());
        verify(fastApiClient, times(1)).getDocumentTable(51L, 1);
    }

    @Test
    @DisplayName("막으면 안 되는 스레드(스트리밍 콜백)에서 불러도 조회는 막혀도 되는 스레드에서 돈다")
    void loadAsyncFromNonBlockingThread() throws Exception {
        // 실제 클라이언트처럼 응답을 기다린다. 이벤트 루프 같은 스레드에서 기다리면 reactor가 예외를 던진다
        when(fastApiClient.getDocumentTable(51L, 1))
                .thenAnswer(invocation -> Mono.delay(Duration.ofMillis(10)).map(tick -> response("등록금", 2027)).block());
        CompletableFuture<AnswerTables> received = new CompletableFuture<>();

        Schedulers.parallel().schedule(() -> loader.loadAsync(List.of(FEE), received::complete));

        assertEquals(1, received.get(5, TimeUnit.SECONDS).tables().size());
    }

    @Test
    @DisplayName("보여 줄 표가 없으면 조회 없이 바로 넘기고, 조회를 시작하지 못하면 표 없이 넘긴다")
    void loadAsyncWithoutTablesOrExecutor() {
        AnswerTableLoader full = new AnswerTableLoader(fastApiClient, task -> {
            throw new RejectedExecutionException("가득 참");
        });
        AtomicReference<AnswerTables> received = new AtomicReference<>();

        full.loadAsync(List.of(), received::set);
        assertEquals(AnswerTables.EMPTY, received.get());

        full.loadAsync(List.of(FEE), received::set);
        assertEquals(List.of(new AnswerTables.Lookup(51L, 1, null, "request_failed")), received.get().lookups());
        verify(fastApiClient, never()).getDocumentTable(any(), anyInt());
    }

    private static FastApiDocumentTableResponse response(String title, Integer academicYear) {
        return new FastApiDocumentTableResponse(51L, 1, new FastApiDocumentTableResponse.Table(
                title, academicYear, "raw", HEADER, LINES, List.of("※ 입학금 별도")), null);
    }
}

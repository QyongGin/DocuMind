package com.documind.documind.domain.chat;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentEdition;
import com.documind.documind.domain.document.DocumentOrigin;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentSource;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTableResponse;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 답에 붙일 표 조회와 다른 해 판 단위 테스트. 데이터는 지어낸 학교(가나대학)다.
 */
class AnswerTableLoaderTest {

    private static final List<String> HEADER = List.of("|계열|등록금|", "|---|---|");
    private static final List<String> LINES = List.of("|계열|등록금|", "|---|---|", "|공학|380만원|");
    private static final TableRef FEE = new TableRef(51L, 1);
    private static final TableRef QUOTA = new TableRef(52L, 3);
    private static final String QUESTION = "가나대학 등록금 얼마예요?";
    // 지원현황 2024, 2025, 2026년 판. 표 번호는 해마다 다르다
    private static final TableRef Y2024 = new TableRef(64L, 5);
    private static final TableRef Y2025 = new TableRef(65L, 2);
    private static final TableRef Y2026 = new TableRef(66L, 1);

    private final FastApiClient fastApiClient = mock(FastApiClient.class);
    private final DocumentRepository documentRepository = mock(DocumentRepository.class);
    private final List<Document> documents = new ArrayList<>();
    private final AnswerTableLoader loader = new AnswerTableLoader(fastApiClient, documentRepository, 2);

    @BeforeEach
    void setUp() {
        document(51L, "가나대학 등록금 안내", null, null);
        document(52L, "가나대학 모집요강", null, null);
        when(documentRepository.findByIdAndIsActiveTrue(any())).thenAnswer(invocation -> documents.stream()
                .filter(document -> document.getId().equals(invocation.getArgument(0))).findFirst());
        when(documentRepository.findAllByGroupKeyAndIsActiveTrueAndAcademicYearNotNullOrderByAcademicYearDescIdAsc(any()))
                .thenAnswer(invocation -> documents.stream()
                        .filter(document -> invocation.getArgument(0).equals(document.getGroupKey()))
                        .filter(document -> document.getAcademicYear() != null)
                        .sorted(Comparator.comparing(Document::getAcademicYear).reversed()).toList());
    }

    // ---- 표 하나

    @Test
    @DisplayName("조회한 표를 화면용 표로 바꾼다: 제목에 학년도, 문서 제목과 참고한 문서, 줄, 주석")
    void loadsTables() {
        givenTable(FEE, "Ⅰ. 등록금 > 1. 계열별 등록금", 2027);

        AnswerTables tables = loader.load(List.of(FEE), QUESTION);

        ReferenceDocument reference = new ReferenceDocument("학교 홈페이지", null, "가나대학 등록금 안내", null, List.of(), null);
        assertEquals(List.of(new AnswerTable(51L, 1, "2027학년도 계열별 등록금", "가나대학 등록금 안내", 2027, "raw", HEADER, LINES,
                List.of("※ 입학금 별도"), reference, List.of())), tables.tables());
        assertEquals(List.of(new AnswerTables.Lookup(51L, 1, "2027학년도 계열별 등록금", null)), tables.lookups());
        // 묶음이 없는 문서는 다른 해 판을 찾지 않는다
        verify(fastApiClient, never()).getDocumentTables(any());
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
    @DisplayName("표가 없으면 AI 서버가 준 이유를, 줄이 없거나 문서를 지웠으면 그 이유를 남기고 나머지 표는 붙인다")
    void missingTablesKeepReason() {
        document(53L, "빈 문서", null, null);
        when(fastApiClient.getDocumentTable(51L, 1))
                .thenReturn(new FastApiDocumentTableResponse(51L, 1, null, "table_not_found"));
        givenTable(QUOTA, "모집 인원", 2027);
        when(fastApiClient.getDocumentTable(53L, 1)).thenReturn(new FastApiDocumentTableResponse(53L, 1,
                new FastApiDocumentTableResponse.Table("빈 표", 2027, "raw", null, null, null), null));

        AnswerTables tables = maxTables(4).load(List.of(FEE, QUOTA, new TableRef(53L, 1), new TableRef(99L, 1)), QUESTION);

        assertEquals(List.of("2027학년도 모집 인원"), titles(tables));
        assertEquals(Arrays.asList("table_not_found", null, "empty_table", "document_deleted"),
                tables.lookups().stream().map(AnswerTables.Lookup::reason).toList());
    }

    @Test
    @DisplayName("최대 개수까지만 붙이고, 0이면 조회하지 않는다")
    void limitsTables() {
        givenTable(FEE, "등록금", 2027);
        givenTable(QUOTA, "모집 인원", 2027);

        assertEquals(List.of("2027학년도 등록금"), titles(maxTables(1).load(List.of(FEE, QUOTA), QUESTION)));
        assertEquals(AnswerTables.EMPTY, maxTables(0).load(List.of(FEE, QUOTA), QUESTION));
        verify(fastApiClient, never()).getDocumentTable(52L, 3);

        givenThreeYears();
        maxTables(0).load(List.of(Y2024), QUESTION);
        verify(fastApiClient, never()).getDocumentTables(any());
    }

    @Test
    @DisplayName("표 하나의 조회가 실패하면 그 표만 빼고, AI 서버가 꺼졌으면 남은 표를 부르지 않는다")
    void failuresNeverThrow() {
        when(fastApiClient.getDocumentTable(51L, 1)).thenThrow(new CustomException(ErrorCode.FASTAPI_QUERY_FAILED));
        givenTable(QUOTA, "모집 인원", 2027);

        assertEquals(1, loader.load(List.of(FEE, QUOTA), QUESTION).tables().size());

        FastApiClient down = mock(FastApiClient.class);
        when(down.getDocumentTable(any(), anyInt())).thenThrow(new CustomException(ErrorCode.FASTAPI_CONNECTION_FAILED));
        AnswerTableLoader.Batch batch = new AnswerTableLoader(down, documentRepository, 2).newBatch();

        assertEquals("request_failed", batch.load(List.of(FEE), QUESTION).lookups().get(0).reason());
        assertEquals("request_failed", batch.load(List.of(QUOTA), QUESTION).lookups().get(0).reason());
        verify(down, times(1)).getDocumentTable(any(), anyInt());
    }

    @Test
    @DisplayName("한 묶음에서 같은 표와 같은 문서의 표 목록은 한 번만 부른다")
    void batchCallsOncePerTable() {
        givenThreeYears();
        AnswerTableLoader.Batch batch = loader.newBatch();

        batch.load(List.of(Y2025), QUESTION);
        batch.load(List.of(Y2025, Y2024, new TableRef(64L, 1)), QUESTION);

        verify(fastApiClient, times(1)).getDocumentTable(66L, 1);
        verify(fastApiClient, times(1)).getDocumentTables(64L);
        verify(fastApiClient, times(1)).getDocumentTables(65L);
        verify(fastApiClient, times(1)).getDocumentTables(66L);
    }

    @Test
    @DisplayName("막으면 안 되는 스레드(스트리밍 콜백)에서 불러도 조회는 막혀도 되는 스레드에서 돈다")
    void loadAsyncFromNonBlockingThread() throws Exception {
        // 실제 클라이언트처럼 응답을 기다린다. 이벤트 루프 같은 스레드에서 기다리면 reactor가 예외를 던진다
        when(fastApiClient.getDocumentTable(51L, 1))
                .thenAnswer(invocation -> Mono.delay(Duration.ofMillis(10)).map(tick -> response("등록금", 2027)).block());
        CompletableFuture<AnswerTables> received = new CompletableFuture<>();

        Schedulers.parallel().schedule(() -> loader.loadAsync(List.of(FEE), QUESTION, received::complete));

        assertEquals(1, received.get(5, TimeUnit.SECONDS).tables().size());
    }

    @Test
    @DisplayName("보여 줄 표가 없으면 조회 없이 바로 넘기고, 조회를 시작하지 못하면 표 없이 넘긴다")
    void loadAsyncWithoutTablesOrExecutor() {
        AnswerTableLoader full = new AnswerTableLoader(fastApiClient, documentRepository, 2, task -> {
            throw new RejectedExecutionException("가득 참");
        });
        AtomicReference<AnswerTables> received = new AtomicReference<>();

        full.loadAsync(List.of(), QUESTION, received::set);
        assertEquals(AnswerTables.EMPTY, received.get());

        full.loadAsync(List.of(FEE), QUESTION, received::set);
        assertEquals(List.of(new AnswerTables.Lookup(51L, 1, null, "request_failed")), received.get().lookups());
        verify(fastApiClient, never()).getDocumentTable(any(), anyInt());
    }

    // ---- 다른 해 판

    @Test
    @DisplayName("다른 해 판: 질문에 해가 없으면 가장 최근 판을 보이고, 최근 해 먼저 판 목록을 담고, 보인 문서를 남긴다")
    void showsLatestEdition() {
        givenThreeYears();

        AnswerTables tables = loader.load(List.of(Y2024), "작년 가나학과 경쟁률은?");

        AnswerTable table = tables.tables().get(0);
        assertEquals(List.of("2026학년도 지원현황"), titles(tables));
        assertEquals("가나대학 2026 지원현황", table.reference().title());
        assertEquals(List.of(new TableEdition(2026, 66L, 1), new TableEdition(2025, 65L, 2), new TableEdition(2024, 64L, 5)),
                table.editions());
        assertEquals(Map.of(64L, 66L), tables.shownDocuments());
        assertEquals(List.of(new AnswerTables.Lookup(66L, 1, "2026학년도 지원현황", null)), tables.lookups());
    }

    @Test
    @DisplayName("다른 해 판: 질문에 적힌 해('2025학년도', '2024년')의 판을 보이고, 없는 해나 숫자뿐인 해면 최근 판이다")
    void showsYearInQuestion() {
        givenThreeYears();

        assertEquals(List.of("2025학년도 지원현황"), titles(loader.load(List.of(Y2026), "2025학년도 경쟁률은?")));
        assertEquals(List.of("2024학년도 지원현황"), titles(loader.load(List.of(Y2026), "2024 년 경쟁률은?")));
        assertEquals(List.of("2025학년도 지원현황"), titles(loader.load(List.of(Y2026), "2019년과 2025년 경쟁률은?")));
        assertEquals(List.of("2026학년도 지원현황"), titles(loader.load(List.of(Y2024), "2019학년도 경쟁률은?")));
        assertEquals(List.of("2026학년도 지원현황"), titles(loader.load(List.of(Y2024), "정원 2024명인 학과는?")));
        assertEquals(List.of("2026학년도 지원현황"), titles(loader.load(List.of(Y2024), null)));
        // 인용한 판을 그대로 보이면 바꾼 문서가 없다
        assertEquals(Map.of(), loader.load(List.of(Y2025), "2025학년도 경쟁률은?").shownDocuments());
    }

    @Test
    @DisplayName("다른 해 판: 같은 표의 여러 해 판을 인용하면 하나만 보이고, 최대 개수는 묶은 뒤에 센다")
    void citedEditionsCountOnce() {
        givenThreeYears();
        givenTable(FEE, "등록금", 2027);

        AnswerTables tables = loader.load(List.of(Y2024, Y2025, FEE, Y2026), QUESTION);

        assertEquals(List.of("2026학년도 지원현황", "2027학년도 등록금"), titles(tables));
        assertEquals(Map.of(64L, 66L, 65L, 66L), tables.shownDocuments());
        // 최대 개수를 채운 뒤에 나온 판도 참고한 문서는 맞춘다
        assertEquals(Map.of(64L, 66L, 65L, 66L), maxTables(1).load(List.of(Y2024, FEE, Y2025), QUESTION).shownDocuments());
    }

    @Test
    @DisplayName("다른 해 판: 한 해에 짝이 둘이면 그 해를 빼고, 짝이 없는 해와 학년도가 없는 문서도 뺀다")
    void dropsAmbiguousYears() {
        givenThreeYears();
        document(75L, "가나대학 2025 지원현황(수정)", "지원현황", 2025);
        givenList(75L, summary(1, "학과명 | 모집 | 지원 | 경쟁"));
        document(76L, "가나대학 지원현황", "지원현황", null);
        document(74L, "가나대학 2023 안내", "지원현황", 2023);
        givenList(74L, summary(1, "계열 | 등록금"));

        assertEquals(List.of(2026, 2024), loader.load(List.of(Y2024), QUESTION).tables().get(0).editions().stream()
                .map(TableEdition::academicYear).toList());
        // 인용한 해에 다른 문서가 있어도 인용한 문서를 그 해 판으로 쓴다
        assertEquals(List.of(2026, 2025, 2024), loader.load(List.of(Y2025), QUESTION).tables().get(0).editions().stream()
                .map(TableEdition::academicYear).toList());
    }

    @Test
    @DisplayName("다른 해 판: 검색 제외 문서도 판에 들고, 지운 문서와 다른 묶음은 들지 않는다")
    void includesSearchExcludedDocuments() {
        givenThreeYears();
        documents.stream().filter(document -> document.getId() == 65L).findFirst().orElseThrow()
                .applyEdition(new DocumentEdition("지원현황", true));
        documents.removeIf(document -> document.getId() == 64L);
        document(77L, "가나대학 2022 등록금", "등록금", 2022);

        assertEquals(List.of(2026, 2025), loader.load(List.of(Y2026), QUESTION).tables().get(0).editions().stream()
                .map(TableEdition::academicYear).toList());
    }

    @Test
    @DisplayName("다른 해 판: 판이 하나이거나 목록을 읽지 못하면 인용한 표를 판 목록 없이 보인다")
    void noEditions() {
        document(81L, "가나대학 2026 안내", "안내", 2026);
        givenTable(new TableRef(81L, 1), "안내", 2026);
        assertEquals(List.of(), loader.load(List.of(new TableRef(81L, 1)), QUESTION).tables().get(0).editions());
        verify(fastApiClient, never()).getDocumentTables(81L);

        // 묶음 값이나 학년도를 모르면 다른 해 문서를 찾지 않는다(묶음 없는 문서끼리 한 묶음이 되지 않게)
        document(82L, "묶음 없는 안내", null, 2026);
        document(83L, "학년도 없는 안내", "안내", null);
        for (long id : new long[]{82L, 83L}) {
            givenTable(new TableRef(id, 1), "안내", 2026);
            assertEquals(1, loader.load(List.of(new TableRef(id, 1)), QUESTION).tables().size());
        }
        verify(documentRepository, times(1))
                .findAllByGroupKeyAndIsActiveTrueAndAcademicYearNotNullOrderByAcademicYearDescIdAsc(any());

        givenThreeYears();
        when(fastApiClient.getDocumentTables(any())).thenThrow(new CustomException(ErrorCode.FASTAPI_QUERY_FAILED));
        AnswerTables tables = loader.load(List.of(Y2024), QUESTION);
        assertEquals(List.of("2024학년도 지원현황"), titles(tables));
        assertEquals(List.of(), tables.tables().get(0).editions());

        doReturn(new FastApiDocumentTablesResponse(64L, List.of(), "load_failed"))
                .when(fastApiClient).getDocumentTables(any());
        assertEquals(List.of("2024학년도 지원현황"), titles(loader.load(List.of(Y2024), QUESTION)));
    }

    @Test
    @DisplayName("다른 해 판: 고른 해의 표를 받지 못하면 인용한 해의 표를 보이고 이유를 남긴다")
    void fallsBackToCitedEdition() {
        givenThreeYears();
        when(fastApiClient.getDocumentTable(66L, 1)).thenReturn(new FastApiDocumentTableResponse(66L, 1, null, "load_failed"));

        AnswerTables tables = loader.load(List.of(Y2024, Y2025), QUESTION);

        assertEquals(List.of("2024학년도 지원현황"), titles(tables));
        assertEquals(List.of("load_failed"), tables.lookups().stream().map(AnswerTables.Lookup::reason)
                .filter(Objects::nonNull).toList());
        assertEquals(Map.of(), tables.shownDocuments());
    }

    @Test
    @DisplayName("판 바꾸기: 그 답에서 고를 수 있는 판만 주고, 줄 수 없으면 조회 실패를 던진다")
    void loadEdition() {
        givenThreeYears();

        assertEquals("2025학년도 지원현황", loader.loadEdition(List.of(FEE, Y2024), Y2025).orElseThrow().title());
        assertEquals("2024학년도 지원현황", loader.loadEdition(List.of(Y2024), Y2024).orElseThrow().title());
        assertEquals(Optional.empty(), loader.loadEdition(List.of(FEE), Y2025));
        assertEquals(Optional.empty(), loader.loadEdition(List.of(Y2024), new TableRef(65L, 9)));

        when(fastApiClient.getDocumentTable(65L, 2)).thenReturn(new FastApiDocumentTableResponse(65L, 2, null, "load_failed"));
        assertEquals(ErrorCode.FASTAPI_QUERY_FAILED,
                assertThrows(CustomException.class, () -> loader.loadEdition(List.of(Y2024), Y2025)).getErrorCode());
    }

    private void givenThreeYears() {
        document(64L, "가나대학 2024 지원현황", "지원현황", 2024);
        document(65L, "가나대학 2025 지원현황", "지원현황", 2025);
        document(66L, "가나대학 2026 지원현황", "지원현황", 2026);
        givenList(64L, summary(1, "계열 | 등록금"), summary(5, "지원학과 | 모집 | 지원 | 경쟁"));
        givenList(65L, summary(2, "학과명 | 모집 | 지원 | 경쟁"));
        givenList(66L, summary(1, "학과명 | 모집 | 지원 | 경쟁률"));
        givenTable(Y2024, "지원현황", 2024);
        givenTable(Y2025, "지원현황", 2025);
        givenTable(Y2026, "지원현황", 2026);
    }

    private void document(Long id, String title, String groupKey, Integer academicYear) {
        Document document = Document.create(null, null, "f-" + id, title + ".pdf", 10L, "application/pdf",
                new DocumentSource(null, null, null, academicYear), null);
        ReflectionTestUtils.setField(document, "id", id);
        document.applyOrigin(new DocumentOrigin("www", "학교", null, title, null, null));
        document.applyEdition(new DocumentEdition(groupKey, false));
        documents.add(document);
    }

    private void givenList(Long documentId, FastApiDocumentTablesResponse.Summary... tables) {
        when(fastApiClient.getDocumentTables(documentId))
                .thenReturn(new FastApiDocumentTablesResponse(documentId, List.of(tables), null));
    }

    private void givenTable(TableRef ref, String title, Integer academicYear) {
        when(fastApiClient.getDocumentTable(ref.documentId(), ref.tableNumber())).thenReturn(response(title, academicYear));
    }

    private AnswerTableLoader maxTables(int maxTables) {
        return new AnswerTableLoader(fastApiClient, documentRepository, maxTables);
    }

    private static FastApiDocumentTablesResponse.Summary summary(int number, String header) {
        return new FastApiDocumentTablesResponse.Summary(number, "", List.of(header));
    }

    private static List<String> titles(AnswerTables tables) {
        return tables.tables().stream().map(AnswerTable::title).toList();
    }

    private static FastApiDocumentTableResponse response(String title, Integer academicYear) {
        return new FastApiDocumentTableResponse(51L, 1, new FastApiDocumentTableResponse.Table(
                title, academicYear, "raw", HEADER, LINES, List.of("※ 입학금 별도")), null);
    }
}

package com.documind.documind.domain.document.review;

import com.documind.documind.domain.chat.TableMatcher;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.notes.LineKey;
import com.documind.documind.domain.document.notes.NotesLedger;
import com.documind.documind.domain.document.notes.NotesLedgerRepository;
import com.documind.documind.domain.document.notes.TableNote;
import com.documind.documind.domain.document.notes.TableNoteRepository;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse.Summary;
import com.documind.documind.global.infra.fastapi.FastApiTableContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 지난 판 주석 대장 물려받기(#358). 이 문서의 표마다 지난 판의 짝 표를 {@link TableMatcher}(해 탭과 같은 규칙)로 찾고,
 * 짝 표의 대장 줄을 줄 비교 글자로 바꿔 이 문서 줄의 {@code key}와 같으면 그 줄을 고른다.
 *
 * <p>이 문서의 표 머리는 AI 서버 table-context의 {@code header}, 지난 판은 표 목록 API의 {@code header}다(두 값은 같은
 * 규칙으로 만든다). 줄 글자는 늘 AI 서버 값({@code key})을 원본으로 보고, 대장 줄만 {@link LineKey}로 바꾼다.</p>
 */
@Component
@RequiredArgsConstructor
public class NotesInheritance {

    private final ReviewDocumentRepository documentRepository;
    private final NotesLedgerRepository ledgerRepository;
    private final TableNoteRepository noteRepository;
    private final FastApiClient fastApiClient;

    /**
     * 지난 판의 대장을 이 문서의 표에 맞춘다. 저장하지 않는다.
     *
     * @param fromDocumentId 지난 판 문서
     * @param context        이 문서의 table-context
     * @return 표마다 고를 줄과 못 맞춘 수
     * @throws CustomException 지난 판이 없으면 DOCUMENT_NOT_FOUND, 대장이 없으면 REVIEW_INVALID, 지난 판 표를 읽지 못하면
     *                         FASTAPI_UNAVAILABLE
     */
    public Result inherit(Long fromDocumentId, List<FastApiTableContext> context) {
        Document from = documentRepository.findActive(fromDocumentId)
                .orElseThrow(() -> new CustomException(ErrorCode.DOCUMENT_NOT_FOUND));
        NotesLedger ledger = ledgerRepository.findById(fromDocumentId)
                .orElseThrow(() -> new CustomException(ErrorCode.REVIEW_INVALID, "지난 판에 대장이 없어요.",
                        Map.of("field", "fromDocumentId")));
        List<TableNote> notes = noteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(fromDocumentId);
        FastApiDocumentTablesResponse theirs = fastApiClient.getDocumentTables(fromDocumentId);
        if (theirs == null || theirs.reason() != null || theirs.tables() == null) {
            throw new CustomException(ErrorCode.FASTAPI_UNAVAILABLE, "지난 판의 표를 읽지 못했어요. 잠시 뒤 다시 해 주세요.");
        }
        List<Summary> mine = context.stream()
                .map(table -> new Summary(table.tableNumber(), table.title(), table.header())).toList();

        List<TableResult> tables = new ArrayList<>();
        List<Integer> unmatchedTables = new ArrayList<>();
        for (FastApiTableContext table : context) {
            Optional<Integer> pair = TableMatcher.match(mine, table.tableNumber(), theirs.tables());
            if (pair.isEmpty()) {
                unmatchedTables.add(table.tableNumber());
                continue;
            }
            int fromTable = pair.get();
            Picked after = pick(notes, fromTable, TableNote.Side.AFTER, table.linesAfter());
            Picked before = pick(notes, fromTable, TableNote.Side.BEFORE, table.linesBefore());
            tables.add(new TableResult(table.tableNumber(), fromTable, after.lines(), before.lines(),
                    after.unmatched() + before.unmatched()));
        }
        return new Result(fromDocumentId, from.getAcademicYear(), ledger.isBeforeReviewed(), tables, unmatchedTables);
    }

    // 짝 표 한쪽의 대장 줄마다 같은 줄 비교 글자의 원문 줄을 찾는다. 원문 줄 하나는 한 번만 고른다
    private static Picked pick(List<TableNote> notes, int fromTable, TableNote.Side side,
                               List<FastApiTableContext.Line> lines) {
        List<FastApiTableContext.Line> available = lines == null ? List.of() : lines;
        Set<Integer> used = new HashSet<>();
        List<FastApiTableContext.Line> picked = new ArrayList<>();
        int unmatched = 0;
        for (TableNote note : notes) {
            if (note.getTableNumber() != fromTable || note.getSide() != side) {
                continue;
            }
            String key = LineKey.of(note.getLineText());
            Optional<FastApiTableContext.Line> found = available.stream()
                    .filter(line -> !used.contains(line.n()) && key.equals(line.key())).findFirst();
            if (found.isEmpty()) {
                unmatched++;
                continue;
            }
            used.add(found.get().n());
            picked.add(found.get());
        }
        picked.sort((a, b) -> Integer.compare(a.n(), b.n()));
        return new Picked(picked, unmatched);
    }

    /**
     * 물려받기 결과.
     *
     * @param fromDocumentId   지난 판 문서
     * @param fromAcademicYear 지난 판 학년도
     * @param beforeReviewed   지난 판 대장이 범례를 정했는지
     * @param tables           짝을 찾은 표마다 고를 줄
     * @param unmatchedTables  이 문서 표 가운데 지난 판에서 짝을 찾지 못한 표 번호
     */
    public record Result(Long fromDocumentId, Integer fromAcademicYear, boolean beforeReviewed,
                         List<TableResult> tables, List<Integer> unmatchedTables) {
    }

    /**
     * 표 하나에서 고를 줄.
     *
     * @param tableNumber     이 문서 표 번호
     * @param fromTableNumber 지난 판의 짝 표 번호
     * @param after           고를 주석 줄(원문 순서)
     * @param before          고를 범례 줄(원문 순서)
     * @param unmatchedLines  지난 판 대장 줄 가운데 이 문서 원문에서 찾지 못한 수
     */
    public record TableResult(int tableNumber, int fromTableNumber, List<FastApiTableContext.Line> after,
                              List<FastApiTableContext.Line> before, int unmatchedLines) {
    }

    // 한쪽에서 고른 줄과 못 맞춘 수
    private record Picked(List<FastApiTableContext.Line> lines, int unmatched) {
    }
}

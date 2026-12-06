package com.documind.documind.domain.document.review;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.change.LedgerSnapshot;
import com.documind.documind.domain.document.notes.LineKey;
import com.documind.documind.domain.document.notes.NotesLedger;
import com.documind.documind.domain.document.notes.TableNote;
import com.documind.documind.global.infra.fastapi.FastApiTableContext;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * 초안을 채우고 바꾸는 규칙(#358). 후보 만들기와 검토 API가 함께 쓴다. DB와 AI 서버를 부르지 않는다.
 */
public final class ReviewDrafts {

    private ReviewDrafts() {
    }

    /**
     * 초안의 빈 칸을 지금 DB 값과 지금 대장으로 채운다(검토를 처음 열 때). 정한 칸은 그대로 둔다.
     *
     * @param draft        지금 초안
     * @param document     문서
     * @param groupMembers 문서의 지금 묶음에 있는 다른 문서
     * @param ledger       지금 반영된 대장. 없으면 null
     * @param context      이 문서의 table-context. 읽지 못했으면 null(이때는 주석을 채우지 않음)
     * @return 채운 초안
     */
    public static ReviewDraft seed(ReviewDraft draft, Document document, List<Long> groupMembers, LedgerSnapshot ledger,
                                   List<FastApiTableContext> context) {
        ReviewDraft seeded = draft;
        if (seeded.groupKey() == null && document.getGroupKey() != null) {
            seeded = seeded.withGroup(document.getGroupKey(),
                    seeded.memberIds() == null ? List.copyOf(groupMembers) : seeded.memberIds());
        }
        if (seeded.academicYear() == null && document.getAcademicYear() != null) {
            seeded = seeded.withAcademicYear(document.getAcademicYear());
        }
        boolean waiting = document.getReviewStatus() == DocumentReviewStatus.PENDING
                || document.getReviewStatus() == DocumentReviewStatus.REJECTED;
        seeded = seeded.withFlags(seeded.yearPrimary() == null ? document.isYearPrimary() : seeded.yearPrimary(),
                seeded.searchable() == null ? waiting || !document.isSearchExcluded() : seeded.searchable());
        if (seeded.notes() == null && ledger != null && context != null) {
            seeded = seeded.withNotes(notesOf(ledger, context));
        }
        return seeded;
    }

    /**
     * 반영된 대장을 초안 주석으로 바꾼다. 대장 줄은 줄 비교 글자로 원문 줄 번호를 찾고, 찾지 못한 줄은 뺀다.
     * 주석을 대장으로 정한 대장이면 줄이 없는 표도 「주석 없음」으로 정한 것으로 둔다.
     *
     * @param ledger  반영된 대장
     * @param context 이 문서의 table-context
     * @return 초안 주석
     */
    public static ReviewDraft.Notes notesOf(LedgerSnapshot ledger, List<FastApiTableContext> context) {
        Map<Integer, ReviewDraft.Table> tables = new TreeMap<>();
        for (FastApiTableContext table : context) {
            List<LedgerSnapshot.Line> lines = ledger.lines().stream()
                    .filter(line -> line.tableNumber() == table.tableNumber()).toList();
            if (lines.isEmpty() && !ledger.afterReviewed()) {
                continue;
            }
            tables.put(table.tableNumber(), new ReviewDraft.Table(
                    locate(lines, TableNote.Side.AFTER, table.linesAfter()),
                    locate(lines, TableNote.Side.BEFORE, table.linesBefore())));
        }
        return new ReviewDraft.Notes(ledger.afterReviewed(), ledger.beforeReviewed(), tables);
    }

    /**
     * 초안 주석을 반영할 대장으로 바꾼다. 줄 순서는 원문 순서(줄 번호)다.
     *
     * @param notes 초안 주석
     * @return 대장 값
     */
    public static LedgerSnapshot ledgerOf(ReviewDraft.Notes notes) {
        List<LedgerSnapshot.Line> lines = new ArrayList<>();
        notes.tables().forEach((number, table) -> {
            for (TableNote.Side side : TableNote.Side.values()) {
                List<ReviewDraft.Line> sorted = table.side(side).stream()
                        .sorted((a, b) -> Integer.compare(order(a), order(b))).toList();
                for (int order = 0; order < sorted.size(); order++) {
                    ReviewDraft.Line line = sorted.get(order);
                    lines.add(new LedgerSnapshot.Line(number, side, order, line.text(),
                            line.source() == null ? TableNote.Source.ADMIN : line.source()));
                }
            }
        });
        return LedgerSnapshot.of(NotesLedger.Origin.REVIEW, notes.afterReviewed(), notes.beforeReviewed(), lines);
    }

    /**
     * 초안 주석의 줄을 지금 원문 줄 번호로 다시 맞춘다(다시 색인 뒤 번호가 바뀌어도 글자로 찾음). 찾지 못한 줄은 뺀다.
     *
     * @param notes   초안 주석
     * @param context 이 문서의 table-context. 읽지 못했으면 null(저장한 번호를 그대로 씀)
     * @return 표 번호마다 쪽마다 줄 번호
     */
    public static Map<Integer, Map<String, List<Integer>>> numbers(ReviewDraft.Notes notes,
                                                                  List<FastApiTableContext> context) {
        Map<Integer, Map<String, List<Integer>>> result = new TreeMap<>();
        notes.tables().forEach((number, table) -> {
            Optional<FastApiTableContext> found = context == null ? Optional.empty()
                    : context.stream().filter(candidate -> candidate.tableNumber() == number).findFirst();
            Map<String, List<Integer>> sides = new LinkedHashMap<>();
            for (TableNote.Side side : TableNote.Side.values()) {
                List<Integer> ns = context == null
                        ? table.side(side).stream().map(ReviewDraft.Line::n).filter(n -> n != null).sorted().toList()
                        : found.map(ctx -> renumber(table.side(side), lines(ctx, side))).orElse(List.of());
                sides.put(side == TableNote.Side.AFTER ? "after" : "before", ns);
            }
            result.put(number, sides);
        });
        return result;
    }

    /**
     * 표의 한쪽 줄.
     *
     * @param table table-context 표
     * @param side  쪽
     * @return 그 쪽 줄. 없으면 빈 목록
     */
    public static List<FastApiTableContext.Line> lines(FastApiTableContext table, TableNote.Side side) {
        List<FastApiTableContext.Line> lines = side == TableNote.Side.AFTER ? table.linesAfter() : table.linesBefore();
        return lines == null ? List.of() : lines;
    }

    // 대장 줄마다 같은 줄 비교 글자의 원문 줄을 찾아 초안 줄로 만든다
    private static List<ReviewDraft.Line> locate(List<LedgerSnapshot.Line> ledgerLines, TableNote.Side side,
                                                 List<FastApiTableContext.Line> lines) {
        List<FastApiTableContext.Line> available = lines == null ? List.of() : lines;
        Set<Integer> used = new HashSet<>();
        List<ReviewDraft.Line> located = new ArrayList<>();
        for (LedgerSnapshot.Line ledgerLine : ledgerLines) {
            if (ledgerLine.side() != side) {
                continue;
            }
            String key = LineKey.of(ledgerLine.text());
            available.stream().filter(line -> !used.contains(line.n()) && key.equals(line.key())).findFirst()
                    .ifPresent(line -> {
                        used.add(line.n());
                        located.add(new ReviewDraft.Line(line.n(), line.text(), ledgerLine.source()));
                    });
        }
        return located;
    }

    private static List<Integer> renumber(List<ReviewDraft.Line> drafted, List<FastApiTableContext.Line> lines) {
        Set<Integer> used = new HashSet<>();
        List<Integer> numbers = new ArrayList<>();
        for (ReviewDraft.Line line : drafted) {
            String key = LineKey.of(line.text());
            lines.stream().filter(candidate -> !used.contains(candidate.n()) && key.equals(candidate.key())).findFirst()
                    .ifPresent(candidate -> {
                        used.add(candidate.n());
                        numbers.add(candidate.n());
                    });
        }
        numbers.sort(Integer::compare);
        return numbers;
    }

    private static int order(ReviewDraft.Line line) {
        return line.n() == null ? Integer.MAX_VALUE : line.n();
    }
}

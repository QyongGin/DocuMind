package com.documind.documind.domain.document.notes;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * 문서 하나의 주석 대장(#349). AI 서버 업로드 Form {@code notes_ledger}와 같은 JSON 모양을 읽고 쓴다.
 *
 * <p>JSON 모양: {@code {"reviewed": {"after": bool, "before": bool}, "tables": {"<표 번호>": {"after": [줄...], "before": [줄...]}}}}.
 * 읽는 규칙은 AI 서버 {@code parse_notes_ledger}와 같다: {@code reviewed}가 없으면 표 뒤만 판정한 것으로 보고, 표 번호는 정수,
 * 줄은 글 배열이다. 줄이 하나도 없는 표는 버린다(표 통째로 주석 없음은 행 0개). 쓸 때는 표 번호 순, 줄은 원문 순이라
 * 같은 대장은 늘 같은 글이 된다.</p>
 *
 * @param afterReviewed  표 뒤 줄(주석)을 판정했는지. 거짓이면 AI 서버가 대장을 무시하고 기호 규칙을 쓴다
 * @param beforeReviewed 표 앞 줄(범례)을 판정했는지
 * @param tables         표 번호마다 주석과 범례 줄. 줄이 하나라도 있는 표만
 */
public record NotesLedgerJson(boolean afterReviewed, boolean beforeReviewed, SortedMap<Integer, Lines> tables) {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String AFTER = "after";
    private static final String BEFORE = "before";

    /**
     * 값을 고정한다(바깥에서 바꿀 수 없게 복사).
     */
    public NotesLedgerJson {
        tables = Collections.unmodifiableSortedMap(new TreeMap<>(tables));
    }

    /**
     * 표 하나의 주석(표 뒤)과 범례(표 앞) 줄. 원문 글자 그대로, 원문 순서.
     *
     * @param after  주석 줄
     * @param before 범례 줄
     */
    public record Lines(List<String> after, List<String> before) {

        /**
         * 목록을 고정한다.
         */
        public Lines {
            after = List.copyOf(after);
            before = List.copyOf(before);
        }
    }

    /**
     * 요청 본문에서 읽은 대장 값(JSON 객체를 바꾼 Map)을 검사해 읽는다.
     *
     * @param raw 문서 하나의 대장 값
     * @return 읽은 대장
     * @throws IllegalArgumentException 모양이 틀리면. 메시지는 화면에 보여도 되는 까닭이다
     */
    public static NotesLedgerJson parse(Object raw) {
        if (!(raw instanceof Map<?, ?> data)) {
            throw new IllegalArgumentException("대장은 JSON 객체여야 해요.");
        }
        Object reviewedRaw = data.containsKey("reviewed") ? data.get("reviewed") : Map.of(AFTER, true);
        if (!(reviewedRaw instanceof Map<?, ?> reviewed)) {
            throw new IllegalArgumentException("reviewed는 객체여야 해요.");
        }
        Object tablesRaw = data.containsKey("tables") ? data.get("tables") : Map.of();
        if (!(tablesRaw instanceof Map<?, ?> tablesMap)) {
            throw new IllegalArgumentException("tables는 객체여야 해요.");
        }
        SortedMap<Integer, Lines> tables = new TreeMap<>();
        for (Map.Entry<?, ?> entry : tablesMap.entrySet()) {
            int number = tableNumber(entry.getKey());
            if (!(entry.getValue() instanceof Map<?, ?> table)) {
                throw new IllegalArgumentException("표 " + entry.getKey() + "의 값은 객체여야 해요.");
            }
            Lines lines = new Lines(lines(table, AFTER, entry.getKey()), lines(table, BEFORE, entry.getKey()));
            if (tables.containsKey(number)) {
                throw new IllegalArgumentException("표 번호 " + number + "이 두 번 있어요.");
            }
            tables.put(number, lines);
        }
        tables.values().removeIf(lines -> lines.after().isEmpty() && lines.before().isEmpty());
        return new NotesLedgerJson(flag(reviewed, AFTER), flag(reviewed, BEFORE), tables);
    }

    /**
     * DB에 반영된 대장 행과 줄로 만든다.
     *
     * @param ledger 대장 행
     * @param notes  그 문서의 줄(순서 상관없음)
     * @return 대장
     */
    public static NotesLedgerJson of(NotesLedger ledger, List<TableNote> notes) {
        SortedMap<Integer, List<TableNote>> byTable = new TreeMap<>();
        for (TableNote note : notes) {
            byTable.computeIfAbsent(note.getTableNumber(), number -> new ArrayList<>()).add(note);
        }
        SortedMap<Integer, Lines> tables = new TreeMap<>();
        byTable.forEach((number, tableNotes) -> tables.put(number,
                new Lines(linesOf(tableNotes, TableNote.Side.AFTER), linesOf(tableNotes, TableNote.Side.BEFORE))));
        return new NotesLedgerJson(ledger.isAfterReviewed(), ledger.isBeforeReviewed(), tables);
    }

    /**
     * DB에 넣을 줄 행을 만든다. 줄 순서는 0부터.
     *
     * @param documentId 문서 PK
     * @param source     줄을 정한 곳
     * @return 표 번호, 쪽(주석, 범례), 순서대로의 줄 행
     */
    public List<TableNote> toTableNotes(Long documentId, TableNote.Source source) {
        List<TableNote> notes = new ArrayList<>();
        tables.forEach((number, lines) -> {
            addNotes(notes, documentId, number, TableNote.Side.AFTER, lines.after(), source);
            addNotes(notes, documentId, number, TableNote.Side.BEFORE, lines.before(), source);
        });
        return notes;
    }

    /**
     * 주석 줄 수(모든 표).
     *
     * @return 표 뒤 줄 수
     */
    public int afterLineCount() {
        return tables.values().stream().mapToInt(lines -> lines.after().size()).sum();
    }

    /**
     * 범례 줄 수(모든 표).
     *
     * @return 표 앞 줄 수
     */
    public int beforeLineCount() {
        return tables.values().stream().mapToInt(lines -> lines.before().size()).sum();
    }

    /**
     * AI 서버 Form {@code notes_ledger}와 변경 기록에 쓰는 JSON 글. 같은 대장은 늘 같은 글이다.
     *
     * @return 대장 JSON 글
     */
    public String toJson() {
        Map<String, Object> reviewed = new LinkedHashMap<>();
        reviewed.put(AFTER, afterReviewed);
        reviewed.put(BEFORE, beforeReviewed);
        Map<String, Object> tableJson = new LinkedHashMap<>();
        tables.forEach((number, lines) -> {
            Map<String, Object> table = new LinkedHashMap<>();
            table.put(AFTER, lines.after());
            table.put(BEFORE, lines.before());
            tableJson.put(String.valueOf(number), table);
        });
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("reviewed", reviewed);
        root.put("tables", tableJson);
        try {
            return JSON.writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("주석 대장을 JSON으로 만들지 못했습니다.", e);
        }
    }

    // 표 번호: AI 서버 int(key)처럼 앞뒤 공백과 부호를 받는다
    private static int tableNumber(Object key) {
        try {
            return Integer.parseInt(String.valueOf(key).strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("표 번호가 정수가 아니에요: " + key);
        }
    }

    // AI 서버 value.get(side) or []: 없거나 null이면 빈 목록, 있으면 글 배열이어야 한다
    private static List<String> lines(Map<?, ?> table, String side, Object tableKey) {
        Object raw = table.get(side);
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list) || !list.stream().allMatch(String.class::isInstance)) {
            throw new IllegalArgumentException("표 " + tableKey + "의 " + side + "는 글 배열이어야 해요.");
        }
        return list.stream().map(String.class::cast).toList();
    }

    // 판정 여부: 없거나 null이면 거짓, 있으면 참거짓 값이어야 한다
    private static boolean flag(Map<?, ?> reviewed, String side) {
        Object value = reviewed.get(side);
        if (value == null) {
            return false;
        }
        if (!(value instanceof Boolean bool)) {
            throw new IllegalArgumentException("reviewed." + side + "는 true나 false여야 해요.");
        }
        return bool;
    }

    private static List<String> linesOf(List<TableNote> notes, TableNote.Side side) {
        return notes.stream()
                .filter(note -> note.getSide() == side)
                .sorted(Comparator.comparingInt(TableNote::getLineOrder))
                .map(TableNote::getLineText)
                .toList();
    }

    private static void addNotes(List<TableNote> notes, Long documentId, int number, TableNote.Side side,
                                 List<String> lines, TableNote.Source source) {
        for (int order = 0; order < lines.size(); order++) {
            notes.add(TableNote.of(documentId, number, side, order, lines.get(order), source));
        }
    }
}

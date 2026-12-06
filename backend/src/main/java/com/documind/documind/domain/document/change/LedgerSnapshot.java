package com.documind.documind.domain.document.change;

import com.documind.documind.domain.document.notes.NotesLedger;
import com.documind.documind.domain.document.notes.TableNote;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * 문서 하나의 주석 대장 한 장의 값(#350). DB 두 표({@link NotesLedger}, {@link TableNote})와 글 두 가지를 오간다.
 *
 * <ul>
 *   <li>색인 JSON: AI 서버 Form {@code notes_ledger}에 보내는 모양. 반영 방법을 고를 때 이 글로 전후를 견준다</li>
 *   <li>기록 JSON: 색인 JSON에 대장을 넣은 길({@code origin})과 줄마다 출처({@code sources})를 더한 모양. 변경 항목의
 *       전후 값으로 남겨 되돌릴 때 출처까지 되살린다</li>
 * </ul>
 *
 * @param afterReviewed  주석(표 뒤 줄)을 대장으로 정했는지
 * @param beforeReviewed 범례(표 앞 줄)를 대장으로 정했는지
 * @param origin         대장을 넣은 길
 * @param lines          대장 줄(표 번호, 쪽, 원문 순서 차례)
 */
public record LedgerSnapshot(boolean afterReviewed, boolean beforeReviewed, NotesLedger.Origin origin, List<Line> lines) {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Comparator<Line> LINE_ORDER = Comparator.comparingInt(Line::tableNumber)
            .thenComparing(Line::side).thenComparingInt(Line::order);

    /**
     * 줄을 차례대로 두고 값을 만든다.
     */
    public LedgerSnapshot {
        Objects.requireNonNull(origin, "origin");
        lines = lines == null ? List.of() : lines.stream().sorted(LINE_ORDER).toList();
    }

    /**
     * 대장 한 장을 만든다.
     *
     * @param origin         대장을 넣은 길
     * @param afterReviewed  주석을 대장으로 정했는지
     * @param beforeReviewed 범례를 대장으로 정했는지
     * @param lines          대장 줄
     * @return 대장 값
     */
    public static LedgerSnapshot of(NotesLedger.Origin origin, boolean afterReviewed, boolean beforeReviewed,
                                    List<Line> lines) {
        return new LedgerSnapshot(afterReviewed, beforeReviewed, origin, lines);
    }

    /**
     * DB에 반영된 대장을 읽는다.
     *
     * @param ledger 대장 한 장
     * @param notes  그 대장의 줄
     * @return 대장 값
     */
    public static LedgerSnapshot read(NotesLedger ledger, List<TableNote> notes) {
        List<Line> lines = notes.stream().map(note -> new Line(note.getTableNumber(), note.getSide(),
                note.getLineOrder(), note.getLineText(), note.getSource())).toList();
        return new LedgerSnapshot(ledger.isAfterReviewed(), ledger.isBeforeReviewed(), ledger.getOrigin(), lines);
    }

    /**
     * AI 서버에 보낼 대장 JSON 글. 표 번호 차례이고 줄은 원문 순서다. 줄이 없는 표는 싣지 않는다.
     *
     * @return {@code {"reviewed": {...}, "tables": {"<번호>": {"after": [...], "before": [...]}}}}
     */
    public String toIndexJson() {
        return write(indexNode());
    }

    /**
     * 변경 항목에 남길 기록 JSON 글. 색인 JSON에 {@code origin}과 줄마다 {@code sources}를 더한다.
     *
     * @return 기록 JSON 글
     */
    public String toItemJson() {
        ObjectNode root = indexNode();
        root.put("origin", origin.name());
        ObjectNode sources = root.putObject("sources");
        tables().forEach((number, sides) -> {
            ObjectNode table = sources.putObject(String.valueOf(number));
            sides.forEach((side, lines) -> {
                ArrayNode array = table.putArray(key(side));
                lines.forEach(line -> array.add(line.source().name()));
            });
        });
        return write(root);
    }

    /**
     * 기록 JSON 글을 읽는다. 출처가 없는 줄은 관리자가 고른 줄로 본다.
     *
     * @param itemJson 기록 JSON 글. null이면 대장이 없던 것이다
     * @return 대장 값. 글이 null이면 null
     * @throws IllegalArgumentException 모양이 틀리면
     */
    public static LedgerSnapshot fromItemJson(String itemJson) {
        if (itemJson == null) {
            return null;
        }
        try {
            JsonNode root = JSON.readTree(itemJson);
            JsonNode reviewed = root.path("reviewed");
            NotesLedger.Origin origin = root.hasNonNull("origin")
                    ? NotesLedger.Origin.valueOf(root.get("origin").asText()) : NotesLedger.Origin.REVIEW;
            List<Line> lines = new ArrayList<>();
            Iterator<Map.Entry<String, JsonNode>> tables = root.path("tables").fields();
            while (tables.hasNext()) {
                Map.Entry<String, JsonNode> table = tables.next();
                int number = Integer.parseInt(table.getKey());
                JsonNode sources = root.path("sources").path(table.getKey());
                for (TableNote.Side side : TableNote.Side.values()) {
                    JsonNode texts = table.getValue().path(key(side));
                    for (int order = 0; order < texts.size(); order++) {
                        JsonNode source = sources.path(key(side)).path(order);
                        lines.add(new Line(number, side, order, texts.get(order).asText(), source.isMissingNode()
                                ? TableNote.Source.ADMIN : TableNote.Source.valueOf(source.asText())));
                    }
                }
            }
            return new LedgerSnapshot(reviewed.path("after").asBoolean(), reviewed.path("before").asBoolean(), origin,
                    lines);
        } catch (JsonProcessingException | RuntimeException e) {
            throw new IllegalArgumentException("주석 대장 기록 JSON 모양이 올바르지 않습니다.", e);
        }
    }

    /**
     * DB에 넣을 대장 줄을 만든다.
     *
     * @param documentId 문서 번호
     * @return 대장 줄 엔티티(저장 전)
     */
    public List<TableNote> toNotes(Long documentId) {
        return lines.stream().map(line -> TableNote.of(documentId, line.tableNumber(), line.side(), line.order(),
                line.text(), line.source())).toList();
    }

    private ObjectNode indexNode() {
        ObjectNode root = JSON.createObjectNode();
        ObjectNode reviewed = root.putObject("reviewed");
        reviewed.put("after", afterReviewed);
        reviewed.put("before", beforeReviewed);
        ObjectNode tables = root.putObject("tables");
        tables().forEach((number, sides) -> {
            ObjectNode table = tables.putObject(String.valueOf(number));
            sides.forEach((side, lines) -> {
                ArrayNode array = table.putArray(key(side));
                lines.forEach(line -> array.add(line.text()));
            });
        });
        return root;
    }

    // 표 번호 차례, 표마다 뒤 줄(after)과 앞 줄(before) 차례로 모은다. 두 쪽 열쇠는 늘 둘 다 있다
    private Map<Integer, Map<TableNote.Side, List<Line>>> tables() {
        Map<Integer, Map<TableNote.Side, List<Line>>> tables = new TreeMap<>();
        for (Line line : lines) {
            tables.computeIfAbsent(line.tableNumber(), number -> {
                Map<TableNote.Side, List<Line>> sides = new TreeMap<>();
                sides.put(TableNote.Side.AFTER, new ArrayList<>());
                sides.put(TableNote.Side.BEFORE, new ArrayList<>());
                return sides;
            }).get(line.side()).add(line);
        }
        return tables;
    }

    private static String key(TableNote.Side side) {
        return side == TableNote.Side.AFTER ? "after" : "before";
    }

    private static String write(JsonNode node) {
        try {
            return JSON.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("주석 대장을 JSON으로 만들지 못했습니다.", e);
        }
    }

    /**
     * 대장 줄 하나.
     *
     * @param tableNumber AI 서버 표 번호
     * @param side        표 뒤(주석)인지 앞(범례)인지
     * @param order       원문 순서(0부터)
     * @param text        원문 줄 글자 그대로
     * @param source      줄을 정한 출처
     */
    public record Line(int tableNumber, TableNote.Side side, int order, String text, TableNote.Source source) {
    }
}

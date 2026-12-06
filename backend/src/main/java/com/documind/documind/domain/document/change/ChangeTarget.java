package com.documind.documind.domain.document.change;

import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.change.DocumentChangeItem.Field;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * 반영 하나에서 문서 하나가 가질 값(#350). 정한 칸만 바꾸고 정하지 않은 칸은 그대로 둔다.
 *
 * <p>값은 변경 항목과 같은 글로 둔다(묶음 값 글자, 학년도 숫자 글, 참거짓 글, 주석 대장 기록 JSON, 검토 상태 이름).
 * 값이 바뀌지 않는 객체이고 칸 메서드는 새 객체를 돌려준다.</p>
 */
public final class ChangeTarget {

    private final Long documentId;
    // 정한 칸만 열쇠로 둔다. 값 null은 그 칸을 비우라는 뜻이다(EnumMap은 null 값을 받는다)
    private final Map<Field, String> values;

    private ChangeTarget(Long documentId, Map<Field, String> values) {
        this.documentId = Objects.requireNonNull(documentId, "documentId");
        this.values = values;
    }

    /**
     * 칸을 아직 정하지 않은 문서 하나.
     *
     * @param documentId 문서 번호
     * @return 빈 목표
     */
    public static ChangeTarget of(Long documentId) {
        return new ChangeTarget(documentId, Collections.unmodifiableMap(new EnumMap<>(Field.class)));
    }

    /**
     * 변경 항목의 글 값으로 만든다(되돌리기, 실패 때 앞 값으로 돌리기).
     *
     * @param documentId 문서 번호
     * @param values     칸마다 항목 글 값
     * @return 목표
     */
    public static ChangeTarget ofItemValues(Long documentId, Map<Field, String> values) {
        ChangeTarget target = of(documentId);
        for (Map.Entry<Field, String> entry : values.entrySet()) {
            target = target.with(entry.getKey(), entry.getValue());
        }
        return target;
    }

    /**
     * 묶음 값을 정한다.
     *
     * @param groupKey 묶음 값. null이나 빈 글이면 묶음에서 뺀다
     * @return 이 칸을 정한 새 목표
     */
    public ChangeTarget groupKey(String groupKey) {
        return with(Field.GROUP_KEY, groupKey == null || groupKey.isBlank() ? null : groupKey.trim());
    }

    /**
     * 학년도를 정한다.
     *
     * @param academicYear 학년도. null이면 비운다
     * @return 이 칸을 정한 새 목표
     */
    public ChangeTarget academicYear(Integer academicYear) {
        return with(Field.ACADEMIC_YEAR, academicYear == null ? null : academicYear.toString());
    }

    /**
     * 대표 문서 표시를 정한다. 같은 묶음, 같은 해의 다른 대표를 끄는 목표는 부르는 쪽이 함께 넣는다.
     *
     * @param yearPrimary 참이면 대표 문서
     * @return 이 칸을 정한 새 목표
     */
    public ChangeTarget yearPrimary(boolean yearPrimary) {
        return with(Field.YEAR_PRIMARY, Boolean.toString(yearPrimary));
    }

    /**
     * 검색 제외를 정한다. 바뀌면 다시 색인한다.
     *
     * @param searchExcluded 참이면 표 조회만 되고 검색에 안 나온다
     * @return 이 칸을 정한 새 목표
     */
    public ChangeTarget searchExcluded(boolean searchExcluded) {
        return with(Field.SEARCH_EXCLUDED, Boolean.toString(searchExcluded));
    }

    /**
     * 주석 대장을 정한다. 바뀌면 다시 색인한다.
     *
     * @param ledger 대장. null이면 대장을 지운다(AI 서버가 기호 규칙으로 주석을 정함)
     * @return 이 칸을 정한 새 목표
     */
    public ChangeTarget notesLedger(LedgerSnapshot ledger) {
        return with(Field.NOTES_LEDGER, ledger == null ? null : ledger.toItemJson());
    }

    /**
     * 검토 상태를 정한다. 승인됨은 색인이 모두 성공한 뒤에 들어간다(그동안 해 탭에 끼지 않게).
     *
     * @param reviewStatus 검토 상태. null이면 검토를 거치지 않은 문서로 둔다
     * @return 이 칸을 정한 새 목표
     */
    public ChangeTarget reviewStatus(DocumentReviewStatus reviewStatus) {
        return with(Field.REVIEW_STATUS, reviewStatus == null ? null : reviewStatus.name());
    }

    /**
     * 문서 번호.
     *
     * @return 문서 번호
     */
    public Long documentId() {
        return documentId;
    }

    /**
     * 정한 칸과 글 값.
     *
     * @return 칸마다 항목 글 값(읽기만)
     */
    public Map<Field, String> values() {
        return values;
    }

    /**
     * 칸을 정했는지.
     *
     * @param field 칸
     * @return 정했으면 참
     */
    public boolean has(Field field) {
        return values.containsKey(field);
    }

    // 칸 하나를 정한 새 목표. 같은 칸을 다시 정하면 뒤 값이 이긴다
    private ChangeTarget with(Field field, String value) {
        Map<Field, String> next = new EnumMap<>(Field.class);
        next.putAll(values);
        next.put(field, value);
        return new ChangeTarget(documentId, Collections.unmodifiableMap(next));
    }

    @Override
    public String toString() {
        return "ChangeTarget{documentId=" + documentId + ", fields=" + values.keySet() + "}";
    }
}

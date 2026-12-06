package com.documind.documind.global.infra.fastapi;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AI 서버 PATCH /documents/{id}/metadata 본문(#345). 칸마다 「보내지 않음, null로 보냄(색인에서 그 칸을 지움),
 * 값으로 보냄」 셋을 가른다. Java null 하나로는 「안 건드림」과 「지움」을 가를 수 없어 보낼 칸만 열쇠로 둔다.
 *
 * <p>값이 바뀌지 않는 객체다. {@code with…}는 새 객체를 돌려준다.</p>
 */
public final class MetadataPatch {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MetadataPatch EMPTY = new MetadataPatch(Map.of());

    // 보낼 칸만 열쇠로 둔다. 값이 null이면 그 칸을 지우라는 뜻이다(LinkedHashMap은 null 값을 받는다)
    private final Map<String, Object> fields;

    private MetadataPatch(Map<String, Object> fields) {
        this.fields = fields;
    }

    /**
     * 고칠 칸이 없는 본문.
     *
     * @return 빈 본문
     */
    public static MetadataPatch empty() {
        return EMPTY;
    }

    /**
     * 묶음 값을 보낸다.
     *
     * @param groupKey 묶음 값. null이면 색인에서 묶음 값을 지운다
     * @return 이 칸을 더한 새 본문
     */
    public MetadataPatch withGroupKey(String groupKey) {
        return with("group_key", groupKey);
    }

    /**
     * 학년도를 보낸다. 표 소개 글의 글자와 임베딩은 바뀌지 않으므로 부르는 쪽이 이어서 표 소개 글을 다시 만든다.
     *
     * @param academicYear 학년도. null이면 색인에서 학년도를 지운다
     * @return 이 칸을 더한 새 본문
     */
    public MetadataPatch withAcademicYear(Integer academicYear) {
        return with("academic_year", academicYear);
    }

    /**
     * 고칠 칸이 없는지.
     *
     * @return 보낼 칸이 없으면 참
     */
    public boolean isEmpty() {
        return fields.isEmpty();
    }

    /**
     * 요청 본문 JSON 글을 만든다. 보내지 않는 칸은 열쇠가 없고, null로 보내는 칸은 {@code null}을 쓴다.
     *
     * @return JSON 글
     */
    public String toJson() {
        try {
            return JSON.writeValueAsString(fields);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("메타데이터 본문을 JSON으로 만들지 못했습니다.", e);
        }
    }

    // 칸 하나를 더한 새 본문. 같은 칸을 다시 주면 뒤 값이 이긴다
    private MetadataPatch with(String name, Object value) {
        Map<String, Object> next = new LinkedHashMap<>(fields);
        next.put(name, value);
        return new MetadataPatch(Collections.unmodifiableMap(next));
    }

    @Override
    public String toString() {
        return toJson();
    }
}

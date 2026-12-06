package com.documind.documind.global.infra.fastapi;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 색인 메타데이터 고치기 본문 단위 테스트. 보내지 않는 칸과 null로 보내는 칸을 가른다.
 */
class MetadataPatchTest {

    @Test
    @DisplayName("보내지 않는 칸은 열쇠가 없다")
    void absentFieldHasNoKey() {
        assertEquals("{\"group_key\":\"가나대학 장학금 안내\"}",
                MetadataPatch.empty().withGroupKey("가나대학 장학금 안내").toJson());
        assertEquals("{\"academic_year\":2026}", MetadataPatch.empty().withAcademicYear(2026).toJson());
    }

    @Test
    @DisplayName("null로 보내는 칸은 열쇠와 null을 쓴다(색인에서 그 칸을 지움)")
    void nullFieldIsSentAsNull() {
        assertEquals("{\"group_key\":null}", MetadataPatch.empty().withGroupKey(null).toJson());
        assertEquals("{\"group_key\":null,\"academic_year\":null}",
                MetadataPatch.empty().withGroupKey(null).withAcademicYear(null).toJson());
    }

    @Test
    @DisplayName("두 칸을 함께 보낼 수 있고, 원래 값은 바뀌지 않는다")
    void bothFieldsAndImmutable() {
        MetadataPatch empty = MetadataPatch.empty();
        MetadataPatch both = empty.withGroupKey("가나대학 학사일정").withAcademicYear(2025);

        assertEquals("{\"group_key\":\"가나대학 학사일정\",\"academic_year\":2025}", both.toJson());
        assertTrue(empty.isEmpty());
        assertFalse(both.isEmpty());
        assertEquals("{}", empty.toJson());
    }
}

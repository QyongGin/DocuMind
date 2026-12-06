package com.documind.documind.domain.document.check;

/**
 * 검사 항목 여덟(#366, 명세 8절).
 */
public enum CheckItem {
    /** 같은 해 여러 문서(대표 없음). */
    SAME_YEAR_MULTI,
    /** 묶음이 있는데 학년도가 빈 문서. */
    YEAR_MISSING,
    /** 해 탭이 뜨지 않는 표. */
    TAB_TABLES,
    /** 원문에서 찾지 못한 주석 대장 줄. */
    NOTES_MISSING,
    /** 가장 최근 대장 반영에서 줄이 바뀐 표. */
    NOTES_CHANGED,
    /** AI 묶음 후보가 약하다고 본 구성원. */
    WEAK_MEMBERS,
    /** DB와 색인 메타데이터가 어긋난 문서. */
    INDEX_MISMATCH,
    /** 내용(해시)이 같은 문서. */
    DUPLICATE_CONTENT
}

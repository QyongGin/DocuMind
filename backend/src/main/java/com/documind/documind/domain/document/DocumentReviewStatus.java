package com.documind.documind.domain.document;

/**
 * 관리자 검토 흐름에서 문서가 있는 자리(#345). 이 기능 전에 올린 문서와 업로드 도구로 올린 문서는 값이 없다(null).
 */
public enum DocumentReviewStatus {

    /** 검토 대기. 검색 제외로 색인되고 묶음 값을 비워 둬 답 화면의 해 탭에 끼지 않는다. */
    PENDING,

    /** 승인되어 반영됨. */
    APPROVED,

    /** 승인 안 함. 검색 제외로 남는다. 검토를 다시 열면 검토 대기가 된다. */
    REJECTED
}

package com.documind.documind.global.exception;

import lombok.Getter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

// 서비스 계층에서 발생하는 비즈니스 예외. RuntimeException을 상속해 트랜잭션 롤백 대상이 됨
@Getter
public class CustomException extends RuntimeException {

    private final ErrorCode errorCode;
    // 실패 응답 detail 칸(#349). 없으면 null
    private final Map<String, Object> detail;

    public CustomException(ErrorCode errorCode) {
        this(errorCode, errorCode.getMessage(), null);
    }

    /**
     * ErrorCode의 상태코드를 쓰되, 사용자에게 보일 메시지를 상황에 맞게 바꾼다.
     *
     * @param errorCode 상태코드를 정하는 에러 코드
     * @param message   응답 메시지. 화면에 그대로 보여도 되는 문장만 넣는다
     */
    public CustomException(ErrorCode errorCode, String message) {
        this(errorCode, message, null);
    }

    /**
     * 실패 응답에 자세한 칸(detail)을 함께 싣는다.
     *
     * @param errorCode 상태코드와 응답 code를 정하는 에러 코드
     * @param message   응답 메시지. 화면에 그대로 보여도 되는 문장만 넣는다
     * @param detail    응답 detail 칸(예: {@code {"field": "academicYear"}}). 없으면 null
     */
    public CustomException(ErrorCode errorCode, String message, Map<String, Object> detail) {
        super(message);
        this.errorCode = errorCode;
        // 칸 순서를 지키고 null 값도 받는다(Map.copyOf는 null 값을 거절함)
        this.detail = detail == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(detail));
    }
}

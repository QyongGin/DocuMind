package com.documind.documind.global.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;

import java.util.Map;

/**
 * 모든 API 응답을 감싸는 공통 응답 형식.
 * 프론트엔드가 success 필드로 성공/실패를 판단한다.
 *
 * <p>실패 응답에는 오류 코드({@code code}, ErrorCode 이름)와 선택 칸 {@code detail}이 더해진다(#349).
 * 두 칸은 값이 있을 때만 JSON에 나오므로, 성공 응답과 detail 없는 실패 응답의 기존 칸은 글자까지 그대로다.</p>
 */
// @Getter: 모든 필드의 getter 메서드 자동 생성 (Lombok)
@Getter
public class ApiResponse<T> {

    private final boolean success;
    private final T data;
    private final String message;
    // 실패 응답의 ErrorCode 이름. 성공 응답과 코드 없는 실패(입력 검증)는 null이라 JSON에서 빠진다
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final String code;
    // 실패의 자세한 칸(예: 틀린 입력 칸 이름). 없으면 JSON에서 빠진다
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final Map<String, Object> detail;

    private ApiResponse(boolean success, T data, String message, String code, Map<String, Object> detail) {
        this.success = success;
        this.data = data;
        this.message = message;
        this.code = code;
        this.detail = detail;
    }

    /** 성공 응답 — data 포함. String을 data로 반환할 때도 이 메서드를 사용한다. */
    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(true, data, null, null, null);
    }

    /**
     * 성공 응답 — data 없이 사용자 안내 메시지만 반환.
     * 삭제·변경처럼 반환할 data가 없는 작업에 사용한다.
     * success(T data)와 String 인수 충돌을 막기 위해 메서드명을 구분한다.
     */
    public static <T> ApiResponse<T> successMessage(String message) {
        return new ApiResponse<>(true, null, message, null, null);
    }

    /** 실패 응답 — 오류 메시지 포함. */
    public static <T> ApiResponse<T> fail(String message) {
        return new ApiResponse<>(false, null, message, null, null);
    }

    /** 실패 응답 — 오류 메시지와 함께 호출자가 이어서 처리할 data를 담는다(예: 같은 파일일 때 기존 문서). */
    public static <T> ApiResponse<T> fail(String message, T data) {
        return new ApiResponse<>(false, data, message, null, null);
    }

    /**
     * 실패 응답 — 오류 메시지와 오류 코드, 선택 칸 detail을 담는다.
     *
     * @param message 화면에 보여도 되는 오류 문장
     * @param data    호출자가 이어서 처리할 값. 없으면 null
     * @param code    ErrorCode 이름
     * @param detail  자세한 칸. 없으면 null(JSON에서 빠짐)
     * @param <T>     data 형
     * @return 실패 응답
     */
    public static <T> ApiResponse<T> fail(String message, T data, String code, Map<String, Object> detail) {
        return new ApiResponse<>(false, data, message, code, detail);
    }
}

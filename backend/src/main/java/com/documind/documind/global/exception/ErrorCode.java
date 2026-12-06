package com.documind.documind.global.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/**
 * 서비스 전체에서 사용하는 에러 코드 목록.
 * HTTP 상태코드와 클라이언트 응답 메시지를 한 곳에서 관리한다.
 */
// @RequiredArgsConstructor: final 필드를 인자로 받는 생성자를 자동 생성 (Lombok)
@Getter
@RequiredArgsConstructor
public enum ErrorCode {

    // 인증
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "아이디 또는 비밀번호가 올바르지 않습니다."),
    INVALID_TOKEN(HttpStatus.UNAUTHORIZED, "유효하지 않은 토큰입니다."),
    EXPIRED_TOKEN(HttpStatus.UNAUTHORIZED, "만료된 토큰입니다."),
    USER_NOT_FOUND(HttpStatus.UNAUTHORIZED, "사용자를 찾을 수 없습니다."),
    WRONG_PASSWORD(HttpStatus.UNAUTHORIZED, "현재 비밀번호가 올바르지 않습니다."),

    // 권한
    ACCESS_DENIED(HttpStatus.FORBIDDEN, "접근 권한이 없습니다."),

    // FastAPI 서버 통신 오류 — 클라이언트가 재시도 가능 여부를 판단하도록 HTTP 상태코드로 구분한다
    // 504: 타임아웃 (잠시 후 재시도 가능)
    FASTAPI_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "AI 서버 응답이 지연되고 있습니다. 잠시 후 다시 시도해주세요."),
    // 503: AI 서버가 올라와 있지 않거나 과부하 상태
    FASTAPI_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "AI 서버가 일시적으로 사용 불가합니다."),
    // 502: 네트워크 레벨 연결 실패 (DNS, 연결 거부 등)
    FASTAPI_CONNECTION_FAILED(HttpStatus.BAD_GATEWAY, "AI 서버에 연결할 수 없습니다."),

    // 문서
    FILE_READ_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "파일을 읽는 중 오류가 발생했습니다."),
    FASTAPI_UPLOAD_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "AI 서버 문서 처리 중 오류가 발생했습니다."),
    FASTAPI_DELETE_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "AI 서버 문서 삭제 중 오류가 발생했습니다."),
    FASTAPI_QUERY_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "AI 서버 질의응답 처리 중 오류가 발생했습니다."),
    DOCUMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "문서를 찾을 수 없습니다."),
    INVALID_FILE_TYPE(HttpStatus.BAD_REQUEST, "지원하지 않는 파일 형식이거나 확장자와 파일 내용이 다릅니다."),
    INVALID_DOCUMENT_SOURCE(HttpStatus.BAD_REQUEST, "문서 출처 정보가 올바르지 않습니다."),
    // 살아 있는(처리 중·완료) 문서에 같은 파일 지문이 있다. 실패한 문서와 지운 문서는 비교하지 않는다
    DUPLICATE_DOCUMENT(HttpStatus.CONFLICT, "이미 올린 문서입니다."),
    // AI 서버가 422로 거절한 문서(암호·배포용 HWP 등). 메시지는 AI 서버가 준 이유로 바꿔 쓴다
    DOCUMENT_UNREADABLE(HttpStatus.UNPROCESSABLE_ENTITY, "문서 내용을 읽을 수 없습니다."),

    // 관리자 문서 검토(#345). 문구는 관리자 화면에 그대로 보인다
    REVIEW_NOT_FOUND(HttpStatus.NOT_FOUND, "검토를 찾을 수 없어요."),
    // 초안 판 번호(draftVersion)가 저장된 값과 다르다(관리자 둘이 같은 문서를 고친 경우)
    REVIEW_DRAFT_STALE(HttpStatus.CONFLICT, "다른 사람이 먼저 고쳤어요. 새로 불러와 주세요."),
    REVIEW_NOT_DECIDED(HttpStatus.CONFLICT, "승인한 검토만 반영할 수 있어요."),
    // 어느 칸이 틀렸는지는 메시지(error.detail)에 적는다
    REVIEW_INVALID(HttpStatus.BAD_REQUEST, "검토 값이 올바르지 않아요."),
    CANDIDATES_RUNNING(HttpStatus.CONFLICT, "후보를 만들고 있어요."),
    DOCUMENT_NOT_READY(HttpStatus.CONFLICT, "문서 처리가 끝난 뒤에 할 수 있어요."),
    ORIGINAL_FILE_MISSING(HttpStatus.CONFLICT, "원본이 서버에 없어 다시 색인할 수 없어요."),
    ORIGINAL_FILE_MISMATCH(HttpStatus.BAD_REQUEST, "올린 파일이 이 문서의 원본과 달라요."),
    GROUP_NOT_FOUND(HttpStatus.NOT_FOUND, "묶음을 찾을 수 없어요."),
    GROUP_CHANGE_INVALID(HttpStatus.BAD_REQUEST, "묶음 작업 값이 올바르지 않아요."),
    CHANGE_NOT_FOUND(HttpStatus.NOT_FOUND, "반영 기록을 찾을 수 없어요."),
    CHANGE_IN_PROGRESS(HttpStatus.CONFLICT, "이 문서는 반영 중이에요."),
    // 되돌리려는 반영 뒤에 같은 문서를 건드린 반영이 있다
    CHANGE_NOT_LATEST(HttpStatus.CONFLICT, "더 최근 반영이 있어 되돌릴 수 없어요."),
    CHANGE_NOT_REVERTIBLE(HttpStatus.CONFLICT, "되돌릴 수 없는 기록이에요."),
    CHECK_NOT_FOUND(HttpStatus.NOT_FOUND, "검사 기록을 찾을 수 없어요."),
    NOTES_LEDGER_INVALID(HttpStatus.BAD_REQUEST, "주석 대장 모양이 올바르지 않아요."),

    // 카테고리
    CATEGORY_NOT_FOUND(HttpStatus.NOT_FOUND, "카테고리를 찾을 수 없습니다."),
    CATEGORY_ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 존재하는 카테고리 이름입니다."),

    // 채팅
    CHAT_SESSION_NOT_FOUND(HttpStatus.NOT_FOUND, "채팅 세션을 찾을 수 없습니다."),
    CHAT_MESSAGE_NOT_FOUND(HttpStatus.NOT_FOUND, "채팅 메시지를 찾을 수 없습니다."),
    // 그 답에서 고를 수 있는 표(다른 해 판 포함)가 아닌 경우
    ANSWER_TABLE_NOT_FOUND(HttpStatus.NOT_FOUND, "이 답에서 볼 수 있는 표가 아닙니다."),
    INVALID_FEEDBACK_SCORE(HttpStatus.BAD_REQUEST, "피드백 점수는 좋아요 또는 싫어요만 가능합니다."),
    // streamId가 만료되거나 이미 소비된 경우 — 클라이언트가 새 세션을 생성하도록 유도
    STREAM_SESSION_NOT_FOUND(HttpStatus.NOT_FOUND, "스트리밍 세션을 찾을 수 없거나 만료되었습니다."),
    STREAM_SESSION_LIMIT_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "스트리밍 요청이 일시적으로 많습니다. 잠시 후 다시 시도해주세요."),

    // 서버
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 내부 오류가 발생했습니다.");

    private final HttpStatus httpStatus;
    private final String message;
}

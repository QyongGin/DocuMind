package com.documind.documind.domain.chat;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * AI 서버 처리 기록의 생성 종료 이유를 읽는다(#404).
 * 모델이 출력 상한(num_predict)까지 쓰고 멈추면 Ollama가 종료 이유를 length로 주고, 그 답은 문장 중간에서 끊긴다.
 */
final class GenerationEnd {

    // Ollama가 출력 상한에 걸렸을 때 주는 종료 이유
    private static final String CAP_REACHED = "length";

    private GenerationEnd() {
    }

    /**
     * 처리 기록이 출력 상한에 걸린 답의 것인지 본다. 기록이나 종료 이유가 없으면(옛 AI 서버, 답을 만들지 않은 경우) 아니다.
     *
     * @param trace AI 서버가 보낸 처리 기록(trace). null일 수 있다
     * @return 출력 상한에 걸려 끊긴 답이면 true
     */
    static boolean truncated(JsonNode trace) {
        return trace != null && CAP_REACHED.equals(trace.path("generation").path("done_reason").asText());
    }
}

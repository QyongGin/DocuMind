package com.documind.documind.domain.document.check;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 검사 결과(#366, {@code GET /api/admin/checks/{id}}, 명세 8절 모양).
 *
 * @param checkId    검사 번호
 * @param scope      범위
 * @param target     대상(문서 번호 글자나 묶음 이름). 전체 범위면 null
 * @param status     RUNNING, DONE, FAILED
 * @param startedAt  시작 시각
 * @param finishedAt 끝난 시각. 진행 중이면 null
 * @param progress   진행(AI 서버 호출 수). 끝났으면 null
 * @param items      항목 결과(끝나기 전에는 빈 목록)
 */
public record CheckResponse(Long checkId, CheckRun.Scope scope, String target, CheckRun.Status status,
                            LocalDateTime startedAt, LocalDateTime finishedAt, Progress progress, List<Item> items) {

    /**
     * 진행.
     *
     * @param done  끝난 AI 서버 호출 수
     * @param total 해야 할 AI 서버 호출 수
     */
    public record Progress(int done, int total) {
    }

    /**
     * 항목 하나의 결과.
     *
     * @param item    항목
     * @param level   OK(0건), WARN(볼 것 있음), SKIPPED(이 범위에서 못 셈)
     * @param count   센 수(항목마다 뜻이 다르다, 명세 8절)
     * @param rows    볼 줄(칸은 항목마다 다르다)
     * @param summary 요약(TAB_TABLES만: withTabs, withoutTabs). 없으면 응답에 없음
     * @param reason  못 센 까닭(SKIPPED), 또는 센 항목에서 일부러 세지 않은 부분의 까닭(INDEX_MISMATCH). 없으면 응답에 없음
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Item(CheckItem item, Level level, int count, List<Map<String, Object>> rows,
                       Map<String, Integer> summary, String reason) {

        /**
         * 센 항목. 0건이면 OK, 아니면 WARN.
         *
         * @param item    항목
         * @param count   센 수
         * @param rows    볼 줄
         * @param summary 요약. 없으면 null
         * @return 결과
         */
        public static Item counted(CheckItem item, int count, List<Map<String, Object>> rows,
                                   Map<String, Integer> summary) {
            return new Item(item, count == 0 ? Level.OK : Level.WARN, count, rows, summary, null);
        }

        /**
         * 못 센 항목.
         *
         * @param item   항목
         * @param reason 까닭
         * @return 결과
         */
        public static Item skipped(CheckItem item, String reason) {
            return new Item(item, Level.SKIPPED, 0, List.of(), null, reason);
        }

        /**
         * 센 항목에 세지 않은 부분의 까닭을 붙인다.
         *
         * @param reason 까닭
         * @return 까닭을 붙인 항목
         */
        public Item withReason(String reason) {
            return new Item(item, level, count, rows, summary, reason);
        }
    }

    /** 항목 결과 단계. */
    public enum Level {
        /** 0건. */
        OK,
        /** 볼 것 있음. */
        WARN,
        /** 이 범위에서 못 셈. */
        SKIPPED
    }
}

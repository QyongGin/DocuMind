package com.documind.documind.domain.chat;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 관리자 개발자 모드의 답 하나 정보(ADR-0050 결정 6, ADR-0052, docs/project/챗봇-답변-형식.md §4).
 *
 * @param messageId        답(메시지) ID
 * @param question         사용자 질문
 * @param createdAt        질문 시각
 * @param rawAnswer        모델 원문 답(출처 번호 포함)
 * @param answer           화면에 보낸 답
 * @param citedSources     답이 쓴 근거 번호(화면에서 지운 출처 번호)
 * @param guidanceAttached 거절 문장만 나가 정해 둔 안내를 붙였는지
 * @param workingLinesRemoved 원문의 확인 줄과 결론 줄머리를 떼고 결론만 화면에 보였는지
 * @param pointerWithoutTable 표 안내 문장이 있는데 보여 줄 표가 없어 화면 답을 거절 문장으로 바꿨는지
 * @param tables           보여 줄 표마다의 조회 결과. 답할 때가 아니라 이 정보를 열 때 다시 조회한 것이다
 * @param sources          근거 후보. N번째가 프롬프트의 [출처 N]이다
 * @param trace            처리 기록(프롬프트, 단계별 걸린 초, 후보별 검색 점수, 모델 설정). 보관 기간이 지났거나 없으면 null
 */
public record ChatDevInfoResponse(
        Long messageId,
        String question,
        LocalDateTime createdAt,
        String rawAnswer,
        String answer,
        List<Integer> citedSources,
        boolean guidanceAttached,
        boolean workingLinesRemoved,
        boolean pointerWithoutTable,
        List<AnswerTables.Lookup> tables,
        List<Map<String, Object>> sources,
        Map<String, Object> trace
) {
}

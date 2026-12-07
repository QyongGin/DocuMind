package com.documind.documind.domain.chat;

import java.util.List;

/**
 * 사용자 화면에 보이는 답(ADR-0050). 모델 원문에서 출처 번호(와 결론 앞의 확인 줄)를 지운 글, 답이 쓴 근거로 만든 참고한 문서,
 * 거절 문장만 있는 답에 붙이는 안내로 이루어진다.
 *
 * @param text          화면에 보이는 답 글(출처 번호를 지우고 꺾쇠 친 링크를 푼 것)
 * @param references    참고한 문서. 거절 문장만 있는 답이면 비어 있다
 * @param guidance      거절 문장만 있는 답에 붙이는 안내. 그 밖에는 null
 * @param citedSources  모델 원문이 쓴 출처 번호(나온 순서, 겹치지 않게). 개발자 모드의 화면 처리 내역에 쓴다
 * @param links         답 글 속 링크(나온 순서)
 * @param workingLinesRemoved 모델 원문의 확인 줄과 결론 줄머리를 떼고 결론만 보였는지. 개발자 모드의 화면 처리 내역에 쓴다
 * @param tableRefs     보여 줄 표. 답이 쓴 근거에 든 표이며 표 글은 {@link AnswerTableLoader}가 조회한다
 * @param citedDocumentIds 답이 쓴 근거의 문서(나온 순서). 다른 해 판을 보였을 때 참고한 문서를 다시 만드는 데 쓴다
 * @param pointerWithoutTable 모델 답에 표 안내 문장이 있는데 보여 줄 표가 없어 거절 문장으로 바꿨는지. 개발자 모드의 화면 처리 내역에 쓴다
 */
public record ScreenAnswer(String text, List<ReferenceDocument> references, RefusalGuidance guidance,
                           List<Integer> citedSources, List<AnswerLink> links, boolean workingLinesRemoved,
                           List<TableRef> tableRefs, List<Long> citedDocumentIds, boolean pointerWithoutTable) {

    /**
     * 거절 문장만 나간 답인지(정해 둔 안내를 붙인 답). 관리자 '못 답한 질문'에 모은다(ADR-0052 결정 5).
     *
     * @return 거절 문장만 있는 답이면 true
     */
    public boolean refusedOnly() {
        return guidance != null;
    }
}

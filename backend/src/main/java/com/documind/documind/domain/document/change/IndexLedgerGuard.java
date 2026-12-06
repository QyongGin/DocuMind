package com.documind.documind.domain.document.change;

import com.documind.documind.domain.document.notes.NotesLedgerRepository;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 색인에만 있는 주석 대장을 지킨다(#374). 다시 색인은 DB의 대장만 실어 보내므로, DB에 대장이 없는데 색인에 대장 표시
 * ({@code notes_reviewed})가 있는 문서를 다시 색인하면 그 표시와 대장 효과가 사라진다. 대장 넣기를 먼저 해야 하는 문서다.
 */
@Component
@RequiredArgsConstructor
public class IndexLedgerGuard {

    /** 반영 항목과 응답에 남기는 까닭 코드: 대장을 DB에 넣어야 다시 색인할 수 있다. */
    public static final String NOTES_LEDGER_NOT_IMPORTED = "NOTES_LEDGER_NOT_IMPORTED";

    private final NotesLedgerRepository ledgerRepository;
    private final FastApiClient fastApiClient;

    /**
     * DB에 대장이 없고 색인에만 대장 표시가 있는지. DB에 대장이 있으면 AI 서버를 부르지 않는다.
     *
     * @param documentId 문서 번호
     * @return 색인에만 대장이 있으면 참
     * @throws CustomException 색인 요약을 읽지 못하면 그 ErrorCode
     */
    public boolean indexOnly(Long documentId) {
        if (ledgerRepository.existsById(documentId)) {
            return false;
        }
        return fastApiClient.getIndexSummary(documentId).notesReviewed();
    }
}

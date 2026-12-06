package com.documind.documind.domain.document.change;

import com.documind.documind.domain.document.DocumentProcessingStatus;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.change.DocumentChangeItem.Field;
import com.documind.documind.domain.document.change.DocumentChangeItem.IndexStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * 서버가 반영 도중 멈췄다 다시 뜰 때 진행 중으로 남은 반영을 어긋남(MISMATCH)으로 바꾼다(#350).
 * 색인을 어디까지 넣었는지 모르므로 되돌리지 않고, 관리자가 「색인 맞추기」로 DB 값을 다시 넣는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocumentChangeRecovery {

    static final String INTERRUPTED = "서버가 다시 시작되어 반영이 끝나지 못했어요. 색인 맞추기를 해 주세요.";
    private static final Set<Field> REINDEX_FIELDS = EnumSet.of(Field.SEARCH_EXCLUDED, Field.NOTES_LEDGER);

    private final DocumentChangeRepository changeRepository;
    private final DocumentChangeItemRepository itemRepository;
    private final DocumentRepository documentRepository;

    /**
     * 진행 중으로 남은 반영을 어긋남으로 바꾼다. 넣지 못한 항목은 실패, 다시 색인 중이던 문서는 처리 실패로 둔다.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void markInterrupted() {
        List<DocumentChange> interrupted = changeRepository.findAllByStatus(DocumentChange.Status.APPLYING);
        for (DocumentChange change : interrupted) {
            List<DocumentChangeItem> items = itemRepository.findAllByChangeIdOrderByIdAsc(change.getId());
            items.stream().filter(item -> item.getIndexStatus() == IndexStatus.PENDING)
                    .forEach(item -> item.markIndexStatus(IndexStatus.FAILED));
            List<Long> reindexed = items.stream().filter(item -> REINDEX_FIELDS.contains(item.getField()))
                    .map(DocumentChangeItem::getDocumentId).distinct().toList();
            documentRepository.findAllById(reindexed).stream()
                    .filter(document -> document.getProcessingStatus() == DocumentProcessingStatus.PROCESSING)
                    .forEach(document -> document.failProcessing(0, INTERRUPTED));
            change.markMismatch(INTERRUPTED);
        }
        if (!interrupted.isEmpty()) {
            log.warn("진행 중으로 남은 반영 {}개를 어긋남으로 바꿨습니다. ids={}", interrupted.size(),
                    interrupted.stream().map(DocumentChange::getId).toList());
        }
    }
}

package com.documind.documind.domain.document.change;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

/**
 * 반영의 문서별 전후 값 저장소.
 */
public interface DocumentChangeItemRepository extends JpaRepository<DocumentChangeItem, Long> {

    /**
     * 반영 하나의 항목을 저장 순서대로 읽는다.
     *
     * @param changeId 반영
     * @return 항목. 없으면 빈 목록
     */
    List<DocumentChangeItem> findAllByChangeIdOrderByIdAsc(Long changeId);

    /**
     * 주어진 상태의 반영이 건드리는 문서 가운데 주어진 문서를 찾는다(한 문서에 진행 중인 반영 하나, #350).
     *
     * @param documentIds 문서 번호들
     * @param status      반영 상태
     * @return 그 상태의 반영에 든 문서 번호(겹침 없음)
     */
    @Query("SELECT DISTINCT i.documentId FROM DocumentChangeItem i WHERE i.documentId IN :documentIds"
            + " AND i.changeId IN (SELECT c.id FROM DocumentChange c WHERE c.status = :status)")
    List<Long> findDocumentIdsInChanges(@Param("documentIds") Collection<Long> documentIds,
                                        @Param("status") DocumentChange.Status status);
}

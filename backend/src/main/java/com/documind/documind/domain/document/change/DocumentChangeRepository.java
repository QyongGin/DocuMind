package com.documind.documind.domain.document.change;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

/**
 * 반영 기록 저장소.
 */
public interface DocumentChangeRepository extends JpaRepository<DocumentChange, Long> {

    /**
     * 주어진 상태의 반영을 읽는다(시작 때 진행 중으로 남은 반영 찾기, #350).
     *
     * @param status 반영 상태
     * @return 그 상태의 반영
     */
    List<DocumentChange> findAllByStatus(DocumentChange.Status status);

    /**
     * 이 반영 뒤에 같은 문서를 건드린 반영 가운데 가장 최근 것을 찾는다(되돌리기는 직전 반영만, #351).
     *
     * @param changeId 되돌리려는 반영
     * @param status   막는 반영의 상태(반영됨)
     * @param excluded 막지 않는 종류(색인 맞추기는 값을 바꾸지 않는다)
     * @return 막는 반영 번호. 없으면 null
     */
    @Query("SELECT MAX(c.id) FROM DocumentChange c WHERE c.id > :changeId AND c.status = :status"
            + " AND c.kind <> :excluded AND c.id IN (SELECT i.changeId FROM DocumentChangeItem i WHERE i.documentId IN"
            + " (SELECT j.documentId FROM DocumentChangeItem j WHERE j.changeId = :changeId))")
    Long findLaterChange(@Param("changeId") Long changeId, @Param("status") DocumentChange.Status status,
                         @Param("excluded") DocumentChange.Kind excluded);

    /**
     * 반영 목록(#351). 문서로 거르면 그 문서를 건드린 반영, 묶음으로 거르면 그 묶음 값을 바꿨거나(앞 또는 뒤 값) 지금 그
     * 묶음에 든 문서를 건드린 반영이다. 정렬은 {@code pageable}이 정한다.
     *
     * @param documentId 문서 번호. 거르지 않으면 null
     * @param groupKey   묶음 값. 거르지 않으면 null
     * @param groupField 묶음 값 칸(항목 칸 이름)
     * @param pageable   쪽과 정렬
     * @return 반영 한 쪽
     */
    @Query("SELECT c FROM DocumentChange c WHERE"
            + " (:documentId IS NULL OR c.id IN (SELECT i.changeId FROM DocumentChangeItem i WHERE i.documentId = :documentId))"
            + " AND (:groupKey IS NULL OR c.id IN (SELECT g.changeId FROM DocumentChangeItem g WHERE"
            + " (g.field = :groupField AND (g.beforeValue = :groupKey OR g.afterValue = :groupKey))"
            + " OR g.documentId IN (SELECT d.id FROM Document d WHERE d.groupKey = :groupKey)))")
    Page<DocumentChange> search(@Param("documentId") Long documentId, @Param("groupKey") String groupKey,
                                @Param("groupField") DocumentChangeItem.Field groupField, Pageable pageable);
}

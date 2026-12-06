package com.documind.documind.domain.document.check;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.change.DocumentChange;
import com.documind.documind.domain.document.change.DocumentChangeItem;
import com.documind.documind.domain.document.review.DocumentReview;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 검사가 읽는 값(#366). 잠그지 않고 읽기만 한다.
 */
public interface CheckDataRepository extends Repository<Document, Long> {

    /**
     * 살아 있는 문서 모두.
     *
     * @return 문서(번호 차례)
     */
    @Query("SELECT d FROM Document d WHERE d.isActive = true ORDER BY d.id")
    List<Document> findAllActive();

    /**
     * 묶음 하나의 살아 있는 문서.
     *
     * @param groupKey 묶음 값
     * @return 그 묶음 문서(번호 차례)
     */
    @Query("SELECT d FROM Document d WHERE d.groupKey = :groupKey AND d.isActive = true ORDER BY d.id")
    List<Document> findGroup(@Param("groupKey") String groupKey);

    /**
     * 살아 있는 문서 하나.
     *
     * @param id 문서 번호
     * @return 문서
     */
    @Query("SELECT d FROM Document d WHERE d.id = :id AND d.isActive = true")
    Optional<Document> findActive(@Param("id") Long id);

    /**
     * 문서들의 주석 대장 항목 가운데 반영된 것(최근 반영 먼저). 문서마다 첫 줄이 가장 최근이다.
     *
     * @param documentIds 문서 번호들(비어 있으면 안 됨)
     * @param field       주석 대장 칸
     * @param status      반영 상태(반영됨)
     * @param excluded    세지 않을 반영 종류(비어 있으면 안 됨)
     * @return 항목
     */
    @Query("SELECT i FROM DocumentChangeItem i WHERE i.documentId IN :documentIds AND i.field = :field"
            + " AND i.changeId IN (SELECT c.id FROM DocumentChange c WHERE c.status = :status"
            + " AND c.kind NOT IN :excluded)"
            + " ORDER BY i.changeId DESC, i.id DESC")
    List<DocumentChangeItem> findLedgerItems(@Param("documentIds") Collection<Long> documentIds,
                                             @Param("field") DocumentChangeItem.Field field,
                                             @Param("status") DocumentChange.Status status,
                                             @Param("excluded") Collection<DocumentChange.Kind> excluded);

    /**
     * 문서들의 열린 검토(학년도 후보를 읽는다).
     *
     * @param documentIds 문서 번호들(비어 있으면 안 됨)
     * @param state       검토 상태(열림)
     * @return 열린 검토
     */
    @Query("SELECT r FROM DocumentReview r WHERE r.documentId IN :documentIds AND r.state = :state")
    List<DocumentReview> findReviews(@Param("documentIds") Collection<Long> documentIds,
                                     @Param("state") DocumentReview.State state);

    /**
     * 주석 대장이 있는 문서 번호.
     *
     * @param documentIds 문서 번호들(비어 있으면 안 됨)
     * @return 대장이 있는 문서 번호
     */
    @Query("SELECT l.documentId FROM NotesLedger l WHERE l.documentId IN :documentIds")
    List<Long> findLedgerDocumentIds(@Param("documentIds") Collection<Long> documentIds);
}

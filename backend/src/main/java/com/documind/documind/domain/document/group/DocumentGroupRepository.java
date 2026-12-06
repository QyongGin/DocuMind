package com.documind.documind.domain.document.group;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.review.DocumentReview;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

/**
 * 묶음 목록, 묶음 하나, 묶음 작업이 읽는 문서(#366). 잠그지 않는다(반영 엔진이 반영할 때 잠근다).
 */
public interface DocumentGroupRepository extends Repository<Document, Long> {

    /**
     * 묶음에 든 살아 있는 문서 모두.
     *
     * @return 묶음 값이 있는 문서(번호 차례)
     */
    @Query("SELECT d FROM Document d WHERE d.groupKey IS NOT NULL AND d.isActive = true ORDER BY d.id")
    List<Document> findAllGrouped();

    /**
     * 묶음 하나의 살아 있는 문서.
     *
     * @param groupKey 묶음 값
     * @return 그 묶음 문서(번호 차례)
     */
    @Query("SELECT d FROM Document d WHERE d.groupKey = :groupKey AND d.isActive = true ORDER BY d.id")
    List<Document> findGroup(@Param("groupKey") String groupKey);

    /**
     * 묶음들의 살아 있는 문서.
     *
     * @param groupKeys 묶음 값들(비어 있으면 안 됨)
     * @return 그 묶음 문서(번호 차례)
     */
    @Query("SELECT d FROM Document d WHERE d.groupKey IN :groupKeys AND d.isActive = true ORDER BY d.id")
    List<Document> findGroups(@Param("groupKeys") Collection<String> groupKeys);

    /**
     * 살아 있는 문서를 번호로 읽는다.
     *
     * @param ids 문서 번호들(비어 있으면 안 됨)
     * @return 살아 있는 문서(없는 번호는 빠진다)
     */
    @Query("SELECT d FROM Document d WHERE d.id IN :ids AND d.isActive = true ORDER BY d.id")
    List<Document> findActive(@Param("ids") Collection<Long> ids);

    /**
     * 검토 대기 문서의 열린 검토 초안(목록의 {@code pendingCount}, 그 묶음에 들어올 예정인 문서 수).
     *
     * @param status 문서 검토 상태(검토 대기)
     * @param state  검토 상태(열림)
     * @return 초안 JSON
     */
    @Query("SELECT r.draftJson FROM DocumentReview r, Document d WHERE d.id = r.documentId AND d.isActive = true"
            + " AND d.reviewStatus = :status AND r.state = :state AND r.draftJson IS NOT NULL")
    List<String> findPendingDrafts(@Param("status") DocumentReviewStatus status,
                                   @Param("state") DocumentReview.State state);
}

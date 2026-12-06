package com.documind.documind.domain.document.change;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentProcessingStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

/**
 * 반영 엔진이 문서 행을 잠그고, 행위 메서드가 없는 두 칸(처리 상태 「처리 중」, 검토 상태 비우기)을 고치는 저장소(#350).
 *
 * <p>두 고침은 JPQL 일괄 갱신이라 영속성 컨텍스트의 엔티티 값을 바꾸지 않는다. 같은 트랜잭션에서 그 문서 엔티티를 더
 * 고치지 않는 자리(트랜잭션 끝)에서만 부른다. 그러지 않으면 엔티티 갱신이 옛 값을 다시 쓴다.</p>
 */
public interface ChangeDocumentRepository extends Repository<Document, Long> {

    /**
     * 살아 있는 문서 행을 번호 차례로 잠가 읽는다(SELECT … FOR UPDATE). 번호 차례라 두 반영이 서로 기다리며 막히지 않는다.
     *
     * @param ids 문서 번호들
     * @return 살아 있는 문서(없는 번호는 빠진다)
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM Document d WHERE d.id IN :ids AND d.isActive = true ORDER BY d.id")
    List<Document> lockActive(@Param("ids") Collection<Long> ids);

    /**
     * 문서들의 처리 상태를 바꾼다(다시 색인 시작).
     *
     * @param ids    문서 번호들
     * @param status 처리 상태
     * @return 바꾼 행 수
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Document d SET d.processingStatus = :status WHERE d.id IN :ids")
    int updateProcessingStatus(@Param("ids") Collection<Long> ids, @Param("status") DocumentProcessingStatus status);

    /**
     * 문서들의 검토 상태를 비운다(검토를 거치지 않은 문서로 되돌림). {@code Document}에는 이 행위가 없다.
     *
     * @param ids 문서 번호들
     * @return 바꾼 행 수
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Document d SET d.reviewStatus = NULL WHERE d.id IN :ids")
    int clearReviewStatus(@Param("ids") Collection<Long> ids);
}

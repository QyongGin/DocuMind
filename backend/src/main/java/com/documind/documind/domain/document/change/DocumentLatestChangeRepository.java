package com.documind.documind.domain.document.change;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

/**
 * 문서마다 그 문서를 건드린 가장 최근 반영의 상태를 한 번에 읽는다(문서 목록의 {@code lastChangeStatus}, #349).
 * 목록의 문서 수만큼 따로 읽지 않으려고 문서 번호 목록으로 한 번에 묻는다.
 */
public interface DocumentLatestChangeRepository extends Repository<DocumentChangeItem, Long> {

    /**
     * 문서마다 가장 최근(가장 큰 번호) 반영의 상태. 반영 기록이 없는 문서는 결과에 없다.
     * 한 반영에 같은 문서의 항목이 여럿이면 같은 줄이 여러 번 나올 수 있다.
     *
     * @param documentIds 문서 PK 목록(비어 있으면 안 됨)
     * @return 문서 번호와 반영 상태
     */
    @Query("SELECT i.documentId AS documentId, c.status AS status "
            + "FROM DocumentChangeItem i, DocumentChange c "
            + "WHERE c.id = i.changeId AND i.documentId IN :documentIds "
            + "AND i.changeId = (SELECT MAX(j.changeId) FROM DocumentChangeItem j WHERE j.documentId = i.documentId)")
    List<LatestChangeStatus> findLatestStatuses(@Param("documentIds") Collection<Long> documentIds);

    /**
     * 문서 하나의 가장 최근 반영 상태.
     */
    interface LatestChangeStatus {

        /**
         * @return 문서 PK
         */
        Long getDocumentId();

        /**
         * @return 반영 상태
         */
        DocumentChange.Status getStatus();
    }
}

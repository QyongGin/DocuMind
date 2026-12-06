package com.documind.documind.domain.document.change;

import com.documind.documind.domain.document.Document;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

/**
 * 반영 미리 보기가 읽는 문서(#351). 잠그지 않고 읽기만 한다.
 */
public interface ChangePreviewDocumentRepository extends Repository<Document, Long> {

    /**
     * 살아 있는 문서를 번호로 읽는다.
     *
     * @param ids 문서 번호들(비어 있으면 안 됨)
     * @return 살아 있는 문서(없는 번호는 빠진다)
     */
    @Query("SELECT d FROM Document d WHERE d.id IN :ids AND d.isActive = true")
    List<Document> findActive(@Param("ids") Collection<Long> ids);

    /**
     * 묶음들에 든 살아 있는 문서를 읽는다. 학년도가 없는 문서도 읽는다(경고로 알린다).
     *
     * @param groupKeys 묶음 값들(비어 있으면 안 됨)
     * @return 그 묶음 문서
     */
    @Query("SELECT d FROM Document d WHERE d.groupKey IN :groupKeys AND d.isActive = true")
    List<Document> findActiveInGroups(@Param("groupKeys") Collection<String> groupKeys);
}

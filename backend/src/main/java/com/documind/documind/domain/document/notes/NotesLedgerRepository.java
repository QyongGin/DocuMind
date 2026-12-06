package com.documind.documind.domain.document.notes;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

/**
 * 반영된 주석 대장 저장소. PK는 문서 번호다.
 */
public interface NotesLedgerRepository extends JpaRepository<NotesLedger, Long> {

    /**
     * 여러 문서의 대장을 한 번에 읽는다(문서 목록의 N+1 막기).
     *
     * @param documentIds 문서 번호들
     * @return 대장이 있는 문서의 대장
     */
    List<NotesLedger> findAllByDocumentIdIn(Collection<Long> documentIds);
}

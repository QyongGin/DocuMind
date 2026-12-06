package com.documind.documind.domain.document.change;

import org.springframework.data.jpa.repository.JpaRepository;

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
}

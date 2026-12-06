package com.documind.documind.domain.document.change;

import org.springframework.data.jpa.repository.JpaRepository;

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
}

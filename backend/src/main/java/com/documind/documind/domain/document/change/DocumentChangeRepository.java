package com.documind.documind.domain.document.change;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 반영 기록 저장소.
 */
public interface DocumentChangeRepository extends JpaRepository<DocumentChange, Long> {
}

package com.documind.documind.domain.document.check;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 검사 기록 저장소.
 */
public interface CheckRunRepository extends JpaRepository<CheckRun, Long> {
}

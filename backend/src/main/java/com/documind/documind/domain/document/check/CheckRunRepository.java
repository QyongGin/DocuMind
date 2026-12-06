package com.documind.documind.domain.document.check;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/**
 * 검사 기록 저장소.
 */
public interface CheckRunRepository extends JpaRepository<CheckRun, Long> {

    /**
     * 주어진 상태의 검사(시작 때 진행 중으로 남은 검사 찾기, #366).
     *
     * @param status 검사 상태
     * @return 그 상태의 검사
     */
    List<CheckRun> findAllByStatus(CheckRun.Status status);
}

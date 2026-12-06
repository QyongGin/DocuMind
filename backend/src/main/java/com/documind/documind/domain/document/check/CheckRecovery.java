package com.documind.documind.domain.document.check;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 서버가 다시 뜰 때 진행 중으로 남은 검사를 실패로 둔다(#366). 검사는 메모리의 실행기에서 돌아 재시작하면 이어지지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CheckRecovery {

    private final CheckRunRepository runRepository;

    /**
     * RUNNING 검사를 FAILED로 둔다.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void markInterrupted() {
        runRepository.findAllByStatus(CheckRun.Status.RUNNING).forEach(run -> {
            log.warn("서버 재시작으로 끊긴 검사를 실패로 둡니다. checkId={}", run.getId());
            run.fail();
        });
    }
}

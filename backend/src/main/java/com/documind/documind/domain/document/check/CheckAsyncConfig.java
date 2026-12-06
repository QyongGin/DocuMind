package com.documind.documind.domain.document.check;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

/**
 * 검사 실행기(#366). 전체 범위 검사는 문서 수만큼 AI 서버를 읽어 오래 걸리므로, 업로드와 반영이 쓰는 문서 처리 실행기와
 * 나눠 그 줄을 막지 않게 한다. 검사는 읽기만 하므로 반영과 겹쳐도 된다.
 */
@Configuration
public class CheckAsyncConfig {

    /**
     * 검사 실행기. 기본은 한 줄(검사끼리 AI 서버를 겹쳐 읽지 않게).
     *
     * @param poolSize      스레드 수
     * @param queueCapacity 대기열 크기
     * @return 검사 실행기
     */
    @Bean(name = "checkExecutor")
    public Executor checkExecutor(@Value("${document.check.pool-size:1}") int poolSize,
                                  @Value("${document.check.queue-capacity:10}") int queueCapacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(poolSize);
        executor.setMaxPoolSize(poolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("document-check-");
        executor.initialize();
        return executor;
    }
}

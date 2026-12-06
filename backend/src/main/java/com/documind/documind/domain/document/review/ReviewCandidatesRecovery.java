package com.documind.documind.domain.document.review;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 서버가 다시 뜰 때 만드는 중으로 남은 후보 만들기를 실패로 바꾼다(#358). 그대로 두면 그 문서는 후보를 다시 만들 수 없다
 * (만드는 중이면 409).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewCandidatesRecovery {

    static final String INTERRUPTED = "서버가 다시 시작되어 추천을 끝내지 못했어요. 다시 만들어 주세요.";

    private final DocumentReviewRepository reviewRepository;

    /**
     * 만드는 중으로 남은 후보 만들기를 실패로 바꾼다.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void markInterrupted() {
        List<DocumentReview> running = reviewRepository.findAllByCandidatesStatus(DocumentReview.CandidatesStatus.RUNNING);
        running.forEach(review -> review.failCandidates(INTERRUPTED));
        if (!running.isEmpty()) {
            log.warn("만드는 중으로 남은 후보 만들기 {}개를 실패로 바꿨습니다.", running.size());
        }
    }
}

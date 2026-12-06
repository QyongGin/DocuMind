package com.documind.documind.domain.document.review;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 문서 검토 저장소.
 */
public interface DocumentReviewRepository extends JpaRepository<DocumentReview, Long> {

    /**
     * 문서의 검토를 상태로 찾는다. 열린 검토는 문서마다 하나다.
     *
     * @param documentId 문서 번호
     * @param state      검토 상태
     * @return 그 상태의 검토. 없으면 empty
     */
    Optional<DocumentReview> findByDocumentIdAndState(Long documentId, DocumentReview.State state);

    /**
     * 문서의 가장 최근 검토(닫힌 것 포함).
     *
     * @param documentId 문서 번호
     * @return 가장 최근 검토. 없으면 empty
     */
    Optional<DocumentReview> findFirstByDocumentIdOrderByIdDesc(Long documentId);

    /**
     * 후보 만들기 상태로 검토를 찾는다(서버가 다시 뜰 때 멈춘 후보 만들기를 찾음).
     *
     * @param status 후보 만들기 상태
     * @return 그 상태의 검토
     */
    List<DocumentReview> findAllByCandidatesStatus(DocumentReview.CandidatesStatus status);
}

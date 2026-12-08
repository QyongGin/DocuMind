package com.documind.documind.domain.chat;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/** chat_messages 테이블 CRUD를 담당하는 JPA Repository */
public interface ChatMessageRepository extends JpaRepository<ChatMessage, Long> {

    /**
     * 관리자 '확인할 질문' 목록(ADR-0052 결정 5): 거절 문장만 나간 답, 싫어요를 받은 답, 끊긴 답을 한 쪽씩 조회한다.
     *
     * @param refused   거절 문장만 나간 답을 넣을지
     * @param disliked  싫어요를 받은 답을 넣을지
     * @param truncated 모델 출력 상한에 걸려 끊긴 답을 넣을지(#404)
     * @param dislike  싫어요 점수 값
     * @param pageable 쪽과 정렬
     * @return 조건에 맞는 답
     */
    @Query(value = "SELECT m FROM ChatMessage m WHERE (:refused = true AND m.refused = true) "
            + "OR (:truncated = true AND m.truncated = true) "
            + "OR (:disliked = true AND EXISTS "
            + "(SELECT f FROM ChatFeedback f WHERE f.chatMessage = m AND f.score = :dislike))",
            countQuery = "SELECT COUNT(m) FROM ChatMessage m WHERE (:refused = true AND m.refused = true) "
                    + "OR (:truncated = true AND m.truncated = true) "
                    + "OR (:disliked = true AND EXISTS "
                    + "(SELECT f FROM ChatFeedback f WHERE f.chatMessage = m AND f.score = :dislike))")
    Page<ChatMessage> findToCheck(@Param("refused") boolean refused, @Param("disliked") boolean disliked,
                                  @Param("truncated") boolean truncated,
                                  @Param("dislike") Byte dislike, Pageable pageable);

    /** 특정 세션에 속한 메시지를 시간순으로 조회한다. 세션 상세 조회 시 대화 흐름 재현에 사용한다. */
    List<ChatMessage> findByChatSessionIdOrderByCreatedAtAsc(Long sessionId);

    /** messageId + userId로 소유권을 검증하며 메시지를 조회한다. 로그인 사용자의 피드백 저장에 사용한다. */
    @Query("SELECT m FROM ChatMessage m WHERE m.id = :messageId AND m.chatSession.user.id = :userId")
    Optional<ChatMessage> findByIdAndUserId(@Param("messageId") Long messageId, @Param("userId") Long userId);

    /** messageId + sessionKey로 소유권을 검증하며 메시지를 조회한다. 비로그인 사용자의 피드백 저장에 사용한다. */
    @Query("SELECT m FROM ChatMessage m WHERE m.id = :messageId AND m.chatSession.sessionKey = :sessionKey")
    Optional<ChatMessage> findByIdAndSessionKey(
            @Param("messageId") Long messageId,
            @Param("sessionKey") String sessionKey
    );

    /**
     * 세션의 메시지를 JPQL로 일괄 삭제한다.
     * derived delete는 SELECT 후 하나씩 remove()를 호출하는 N+1 DELETE가 발생하므로 JPQL을 직접 작성한다.
     * clearAutomatically: bulk DELETE 후 1차 캐시에 잔류하는 삭제된 엔티티를 제거해 이후 조회가 올바른 결과를 반환하도록 보장한다.
     */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("DELETE FROM ChatMessage m WHERE m.chatSession.id = :sessionId")
    void deleteByChatSessionId(@Param("sessionId") Long sessionId);
}

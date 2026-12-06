package com.documind.documind.domain.document.notes;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

/**
 * 반영된 주석 대장 줄 저장소.
 */
public interface TableNoteRepository extends JpaRepository<TableNote, Long> {

    /**
     * 문서 하나의 대장 줄을 표 번호, 쪽, 원문 순서대로 읽는다(대장 JSON 만들기 순서).
     *
     * @param documentId 문서 번호
     * @return 대장 줄. 없으면 빈 목록
     */
    List<TableNote> findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(Long documentId);

    /**
     * 문서 하나의 대장 줄을 모두 지운다(대장을 통째로 바꿀 때 먼저 부른다).
     *
     * @param documentId 문서 번호
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM TableNote n WHERE n.documentId = :documentId")
    void deleteAllByDocumentId(@Param("documentId") Long documentId);
}

package com.documind.documind.domain.document.review;

import com.documind.documind.domain.document.Document;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * 검토가 읽는 문서 조회(#358): 후보 만들기의 문서 목록, 같은 묶음 문서, 같은 해 대표 문서.
 */
public interface ReviewDocumentRepository extends Repository<Document, Long> {

    /**
     * 살아 있는 문서 전부(후보 만들기의 문서 목록).
     *
     * @return 살아 있는 문서(번호 차례)
     */
    @Query("SELECT d FROM Document d WHERE d.isActive = true ORDER BY d.id")
    List<Document> findAllActive();

    /**
     * 살아 있는 문서 하나를 읽는다.
     *
     * @param id 문서 번호
     * @return 살아 있는 문서. 없으면 empty
     */
    @Query("SELECT d FROM Document d WHERE d.id = :id AND d.isActive = true")
    Optional<Document> findActive(@Param("id") Long id);

    /**
     * 살아 있는 문서 하나를 잠가 읽는다(같은 문서의 후보 만들기 시작과 초안 저장을 줄 세움).
     *
     * @param id 문서 번호
     * @return 살아 있는 문서. 없으면 empty
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM Document d WHERE d.id = :id AND d.isActive = true")
    Optional<Document> lockActive(@Param("id") Long id);

    /**
     * 같은 묶음의 살아 있는 문서(학년도가 없는 문서도).
     *
     * @param groupKey 묶음 값
     * @return 같은 묶음 문서(번호 차례)
     */
    @Query("SELECT d FROM Document d WHERE d.groupKey = :groupKey AND d.isActive = true ORDER BY d.id")
    List<Document> findGroup(@Param("groupKey") String groupKey);

    /**
     * 그 묶음, 그 학년도의 대표 문서.
     *
     * @param groupKey     묶음 값
     * @param academicYear 학년도
     * @return 대표 문서(많아야 하나)
     */
    @Query("SELECT d FROM Document d WHERE d.groupKey = :groupKey AND d.academicYear = :academicYear"
            + " AND d.yearPrimary = true AND d.isActive = true")
    List<Document> findPrimaries(@Param("groupKey") String groupKey, @Param("academicYear") Integer academicYear);
}

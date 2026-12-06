package com.documind.documind.global.infra.fastapi;

import java.time.LocalDate;

/**
 * 업로드 때 AI 서버에 함께 넘기는 문서 단위 메타데이터. AI 서버는 이 값을 청크마다 넣는다(#126 결정 1).
 * 값이 없는 칸은 보내지 않는다.
 *
 * @param ledgerId        문서 대장 ID
 * @param sourceUrl       원래 주소
 * @param postedAt        원래 게시일
 * @param academicYear    학년도
 * @param categoryId      카테고리 PK(M2 검색 범위 좁히기는 번호로 한다)
 * @param categoryName    카테고리 이름(확인·표시용)
 * @param searchExcluded  검색 제외 문서인지. 참이면 AI 서버가 표 조회만 되게 색인한다(#299)
 * @param groupKey        같은 종류 문서를 묶는 값(#345). 비었으면 보내지 않는다
 * @param notesLedgerJson 주석 대장 JSON 글(#345). 비었으면 보내지 않는다(AI 서버가 기호 규칙으로 주석을 정함)
 */
public record FastApiDocumentMetadata(
        String ledgerId,
        String sourceUrl,
        LocalDate postedAt,
        Integer academicYear,
        Long categoryId,
        String categoryName,
        boolean searchExcluded,
        String groupKey,
        String notesLedgerJson
) {

    /** 메타데이터 없이 올릴 때. */
    public static final FastApiDocumentMetadata EMPTY = new FastApiDocumentMetadata(null, null, null, null, null, null,
            false);

    /**
     * 묶음 값과 주석 대장 없이 만든다(지금 업로드 요청과 같다).
     *
     * @param ledgerId       문서 대장 ID
     * @param sourceUrl      원래 주소
     * @param postedAt       원래 게시일
     * @param academicYear   학년도
     * @param categoryId     카테고리 PK
     * @param categoryName   카테고리 이름
     * @param searchExcluded 검색 제외 문서인지
     */
    public FastApiDocumentMetadata(String ledgerId, String sourceUrl, LocalDate postedAt, Integer academicYear,
                                   Long categoryId, String categoryName, boolean searchExcluded) {
        this(ledgerId, sourceUrl, postedAt, academicYear, categoryId, categoryName, searchExcluded, null, null);
    }
}

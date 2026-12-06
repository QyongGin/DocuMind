package com.documind.documind.domain.document;

import com.documind.documind.domain.document.change.DocumentChange;
import lombok.Builder;
import lombok.Getter;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 문서 목록 조회 시 각 문서의 요약 정보를 담는 DTO.
 * summary는 고도화 단계에서 사용하므로 현재는 포함하지 않는다.
 */
@Getter
@Builder
public class DocumentListResponse {

    private static final String NOTES_LEDGER_REVIEWED = "REVIEWED";
    private static final String NOTES_LEDGER_NONE = "NONE";

    private Long id;
    private String originalName;
    private String mimeType;
    private Long fileSize;
    private int chunkCount;
    /** 카테고리 미분류 문서는 null */
    private Long categoryId;
    /** 카테고리 미분류 문서는 null */
    private String categoryName;
    /** 문서 처리 완료까지 걸린 시간(ms). 기존 데이터나 처리 전 문서는 null */
    private Long processingDurationMs;
    /** 문서 색인 처리 상태. 기존 데이터는 READY로 보정한다. */
    private DocumentProcessingStatus processingStatus;
    /** 처리 실패 이유(화면에 그대로 보여도 되는 문장). 실패하지 않았으면 null */
    private String processingError;
    /** 문서 대장 ID. 화면에서 직접 올린 문서는 null */
    private String sourceLedgerId;
    /** 원래 주소. 없으면 null */
    private String sourceUrl;
    /** 원래 게시일. 없으면 null */
    private LocalDate sourcePostedAt;
    /** 학년도. 없으면 null */
    private Integer academicYear;
    /** 관리자 검토 상태. 검토를 거치지 않은 문서는 null */
    private DocumentReviewStatus reviewStatus;
    /** 문서 묶음 값. 묶음이 없거나 검토 대기면 null */
    private String groupKey;
    /** 검색 제외 문서인지 */
    private boolean searchExcluded;
    /** 그 묶음, 그 학년도의 대표 문서인지 */
    private boolean yearPrimary;
    /** 서버에 원본 파일이 있는지 */
    private boolean hasStoredFile;
    /** 반영된 주석 대장이 있으면 "REVIEWED", 없으면 "NONE" */
    private String notesLedger;
    /** 마지막 색인에서 찾지 못한 대장 줄 수. 대장 없이 색인했으면 null */
    private Integer notesLedgerMissing;
    /** 그 문서를 건드린 가장 최근 반영의 상태. 없으면 null */
    private DocumentChange.Status lastChangeStatus;
    private LocalDateTime createdAt;

    /** Document Entity를 DTO로 변환한다. 대장과 반영 기록은 없는 것으로 둔다. */
    public static DocumentListResponse from(Document document) {
        return from(document, false, null);
    }

    /**
     * Document Entity와 따로 모아 읽은 대장 여부, 최근 반영 상태로 DTO를 만든다.
     *
     * @param document         문서
     * @param hasNotesLedger   반영된 주석 대장(notes_ledgers 행)이 있는지
     * @param lastChangeStatus 가장 최근 반영의 상태. 없으면 null
     * @return 목록 한 줄
     */
    public static DocumentListResponse from(Document document, boolean hasNotesLedger,
                                            DocumentChange.Status lastChangeStatus) {
        return DocumentListResponse.builder()
                .id(document.getId())
                .originalName(document.getOriginalName())
                .mimeType(document.getMimeType())
                .fileSize(document.getFileSize())
                .chunkCount(document.getChunkCount())
                .categoryId(document.getCategory() != null ? document.getCategory().getId() : null)
                .categoryName(document.getCategory() != null ? document.getCategory().getName() : null)
                .processingDurationMs(document.getProcessingDurationMs())
                .processingStatus(resolveProcessingStatus(document))
                .processingError(document.getProcessingError())
                .sourceLedgerId(document.getSourceLedgerId())
                .sourceUrl(document.getSourceUrl())
                .sourcePostedAt(document.getSourcePostedAt())
                .academicYear(document.getAcademicYear())
                .reviewStatus(document.getReviewStatus())
                .groupKey(document.getGroupKey())
                .searchExcluded(document.isSearchExcluded())
                .yearPrimary(document.isYearPrimary())
                .hasStoredFile(document.hasStoredFile())
                .notesLedger(hasNotesLedger ? NOTES_LEDGER_REVIEWED : NOTES_LEDGER_NONE)
                .notesLedgerMissing(document.getNotesLedgerMissing())
                .lastChangeStatus(lastChangeStatus)
                .createdAt(document.getCreatedAt())
                .build();
    }

    private static DocumentProcessingStatus resolveProcessingStatus(Document document) {
        return document.getProcessingStatus() != null ? document.getProcessingStatus() : DocumentProcessingStatus.READY;
    }
}

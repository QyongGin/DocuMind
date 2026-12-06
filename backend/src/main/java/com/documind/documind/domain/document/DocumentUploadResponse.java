package com.documind.documind.domain.document;

import lombok.Builder;
import lombok.Getter;

/**
 * 문서 업로드 성공 시 클라이언트에 반환하는 DTO이다.
 */
@Getter
@Builder
public class DocumentUploadResponse {

    private Long documentId;
    private String originalName;
    private Long fileSize;
    private int chunkCount;
    private Long processingDurationMs;
    private DocumentProcessingStatus processingStatus;
    /** 관리자 검토 상태. 검토 모드로 올리면 PENDING, 아니면 null */
    private DocumentReviewStatus reviewStatus;
    /** 서버에 원본 파일을 보관했는지 */
    private boolean hasStoredFile;
}

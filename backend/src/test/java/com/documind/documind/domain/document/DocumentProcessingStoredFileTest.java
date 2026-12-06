package com.documind.documind.domain.document;

import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentMetadata;
import com.documind.documind.global.infra.fastapi.FastApiUploadResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 비동기 색인 처리(#349): 검토 모드로 보관한 원본은 처리 뒤에도 남고, 일반 업로드의 임시 파일은 지운다.
 * {@code @Async} 프록시 없이 객체를 직접 만들어 같은 스레드에서 부른다.
 */
class DocumentProcessingStoredFileTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("보관한 원본은 색인 처리 뒤에도 지우지 않는다")
    void storedOriginal_isKeptAfterProcessing() throws Exception {
        Path stored = Files.writeString(tempDir.resolve("가나대학_원본.pdf"), "%PDF-1.4");

        processingService().processStoredAsync(stored, "가나대학_원본.pdf", 1L, FastApiDocumentMetadata.EMPTY, System.nanoTime());

        assertTrue(Files.exists(stored));
    }

    @Test
    @DisplayName("일반 업로드의 임시 파일은 색인 처리 뒤 지운다")
    void tempFile_isDeletedAfterProcessing() throws Exception {
        Path temp = Files.writeString(tempDir.resolve("가나대학_임시.pdf"), "%PDF-1.4");

        processingService().processAsync(temp, "가나대학_임시.pdf", 1L, FastApiDocumentMetadata.EMPTY, System.nanoTime());

        assertFalse(Files.exists(temp));
    }

    private DocumentProcessingService processingService() {
        DocumentRepository documentRepository = mock(DocumentRepository.class);
        when(documentRepository.findById(anyLong())).thenReturn(Optional.empty());
        FastApiClient fastApiClient = mock(FastApiClient.class);
        when(fastApiClient.uploadDocument(any(Resource.class), anyString(), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenReturn(new FastApiUploadResponse("success", "가나대학.pdf", 2));
        TransactionTemplate transactionTemplate = new TransactionTemplate(mock(PlatformTransactionManager.class));
        return new DocumentProcessingService(documentRepository, fastApiClient, transactionTemplate);
    }
}

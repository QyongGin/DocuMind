package com.documind.documind.domain.document;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.User.Role;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.category.Category;
import com.documind.documind.domain.category.CategoryCreateRequest;
import com.documind.documind.domain.category.CategoryRepository;
import com.documind.documind.domain.category.CategoryResponse;
import com.documind.documind.domain.category.CategoryService;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.DuplicateDocumentException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentMetadata;
import com.documind.documind.global.infra.fastapi.FastApiUploadResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.Resource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 문서 관리 서비스 통합 테스트.
 * FastApiClient는 @MockitoBean으로 대체해 외부 HTTP 호출을 격리한다.
 */
// @SpringBootTest: 전체 애플리케이션 컨텍스트를 로드해 실제 DB(H2 인메모리) 기반으로 검증한다.
// @ActiveProfiles: 테스트 전용 application-test.yaml 설정을 로드한다.
@SpringBootTest
@ActiveProfiles("test")
class DocumentManagementTest {

    @Autowired
    private DocumentService documentService;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CategoryService categoryService;

    @Autowired
    private CategoryRepository categoryRepository;

    // FastApiClient의 실제 HTTP 호출을 Mock으로 대체
    @MockitoBean
    private FastApiClient fastApiClient;

    private User admin;
    private Document activeDoc;
    private static final String ADMIN_USERNAME = "admin";
    // 업로드 검증이 파일 앞부분 서명을 보므로 시험 파일도 형식에 맞는 머리를 갖는다
    private static final byte[] PDF_BYTES = withHead("%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII));
    private static final byte[] HWP_BYTES = withHead(new byte[]{
            (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1});

    private static byte[] withHead(byte[] head) {
        return Arrays.copyOf(head, 100);
    }

    @BeforeEach
    void setUp() {
        // 비동기 업로드 테스트가 공유 빈의 설정을 바꾸므로, 테스트마다 동기 모드로 되돌린다(실행 순서에 따라 결과가 바뀌지 않게)
        ReflectionTestUtils.setField(documentService, "asyncProcessingEnabled", false);

        // 관리자 계정 생성
        admin = userRepository.save(User.create(ADMIN_USERNAME, "encoded-password", Role.ADMIN));

        // 활성 문서 직접 저장 (업로드 파이프라인 우회)
        activeDoc = documentRepository.save(
                Document.create(admin, null, "uuid-file.pdf", "sample.pdf", 1024L, "application/pdf")
        );
    }

    @AfterEach
    void tearDown() {
        documentRepository.deleteAll();
        categoryRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    @DisplayName("문서 목록 조회 - 활성 문서만 반환한다")
    void list_returnsOnlyActiveDocuments() {
        // 논리 삭제된 문서 추가
        Document inactiveDoc = documentRepository.save(
                Document.create(admin, null, "inactive.pdf", "inactive.pdf", 512L, "application/pdf")
        );
        inactiveDoc.deactivate();
        documentRepository.save(inactiveDoc);

        List<DocumentListResponse> result = documentService.list();

        assertEquals(1, result.size());
        assertEquals("sample.pdf", result.get(0).getOriginalName());
    }

    @Test
    @DisplayName("문서 목록 조회 - 최신순으로 정렬한다")
    void list_orderedByCreatedAtDesc() throws InterruptedException {
        // createdAt이 @PrePersist에서 LocalDateTime.now()로 설정되므로
        // 저장 사이에 최소 1ms 간격을 두어 정렬 순서를 결정론적으로 만든다
        Thread.sleep(2);
        documentRepository.save(
                Document.create(admin, null, "older.pdf", "older.pdf", 512L, "application/pdf")
        );
        Thread.sleep(2);
        documentRepository.save(
                Document.create(admin, null, "newest.pdf", "newest.pdf", 512L, "application/pdf")
        );

        List<DocumentListResponse> result = documentService.list();

        // 가장 최근에 저장된 문서가 목록의 첫 번째여야 한다
        assertEquals("newest.pdf", result.get(0).getOriginalName());
    }

    @Test
    @DisplayName("문서 삭제 - is_active=false로 변경하고 FastAPI 청크 삭제를 호출한다")
    void delete_deactivatesDocumentAndCallsFastApi() {
        doNothing().when(fastApiClient).deleteDocument(anyLong());

        documentService.delete(activeDoc.getId());

        Document deleted = documentRepository.findById(activeDoc.getId()).orElseThrow();
        assertFalse(deleted.getIsActive());
        verify(fastApiClient, times(1)).deleteDocument(activeDoc.getId());
    }

    @Test
    @DisplayName("문서 삭제 - FastAPI 호출 실패 시 트랜잭션이 롤백되어 문서가 활성 상태를 유지한다")
    void delete_fastApiFailureRollsBackDeactivation() {
        // FastApiClient의 계약: 삭제 실패 시 CustomException(FASTAPI_DELETE_FAILED)를 던진다
        doThrow(new CustomException(ErrorCode.FASTAPI_DELETE_FAILED))
                .when(fastApiClient).deleteDocument(anyLong());

        CustomException ex = assertThrows(CustomException.class,
                () -> documentService.delete(activeDoc.getId()));
        assertEquals(ErrorCode.FASTAPI_DELETE_FAILED, ex.getErrorCode());

        Document doc = documentRepository.findById(activeDoc.getId()).orElseThrow();
        assertTrue(doc.getIsActive(),
                "FastAPI 실패 시 @Transactional 롤백으로 isActive가 true를 유지해야 한다");
    }

    @Test
    @DisplayName("문서 삭제 - 존재하지 않는 ID는 DOCUMENT_NOT_FOUND 예외를 반환한다")
    void delete_notFoundThrowsException() {
        CustomException ex = assertThrows(CustomException.class,
                () -> documentService.delete(99999L));
        assertEquals(ErrorCode.DOCUMENT_NOT_FOUND, ex.getErrorCode());
    }

    @Test
    @DisplayName("문서 삭제 - 이미 논리 삭제된 문서는 DOCUMENT_NOT_FOUND 예외를 반환한다")
    void delete_alreadyDeactivatedThrowsException() {
        activeDoc.deactivate();
        documentRepository.save(activeDoc);

        CustomException ex = assertThrows(CustomException.class,
                () -> documentService.delete(activeDoc.getId()));
        assertEquals(ErrorCode.DOCUMENT_NOT_FOUND, ex.getErrorCode());
    }

    @Test
    @DisplayName("문서 업로드 - FastAPI 응답 청크 수가 Document에 반영된다")
    void upload_chunkCountUpdated() {
        when(fastApiClient.uploadDocument(any(MultipartFile.class), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenReturn(new FastApiUploadResponse("success", "report.pdf", 7));

        MockMultipartFile file = new MockMultipartFile(
                "file", "report.pdf", "application/pdf", PDF_BYTES
        );

        DocumentUploadResponse response = documentService.upload(file, ADMIN_USERNAME);

        assertEquals(7, response.getChunkCount());
        assertEquals("report.pdf", response.getOriginalName());
        assertEquals(DocumentProcessingStatus.READY, response.getProcessingStatus());
        assertNotNull(response.getProcessingDurationMs());
        assertTrue(response.getProcessingDurationMs() >= 0);

        Document uploaded = documentRepository.findById(response.getDocumentId()).orElseThrow();
        assertEquals(7, uploaded.getChunkCount());
        assertEquals(DocumentProcessingStatus.READY, uploaded.getProcessingStatus());
        assertNotNull(uploaded.getProcessingDurationMs());
    }

    @Test
    @DisplayName("문서 업로드 - 선택한 카테고리가 문서에 저장되고 목록 응답에 반환된다")
    void upload_categorySavedAndReturnedInList() {
        when(fastApiClient.uploadDocument(any(MultipartFile.class), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenReturn(new FastApiUploadResponse("success", "report.pdf", 7));
        Category category = categoryRepository.save(Category.create("학사"));
        MockMultipartFile file = new MockMultipartFile(
                "file", "report.pdf", "application/pdf", PDF_BYTES
        );

        DocumentUploadResponse response = documentService.upload(file, category.getId(), ADMIN_USERNAME);

        DocumentListResponse uploadedResponse = documentService.list().stream()
                .filter(document -> document.getId().equals(response.getDocumentId()))
                .findFirst()
                .orElseThrow();
        assertEquals(category.getId(), uploadedResponse.getCategoryId());
        assertEquals("학사", uploadedResponse.getCategoryName());
    }

    @Test
    @DisplayName("문서 업로드 - 비동기 모드에서는 PROCESSING 상태를 즉시 반환하고 백그라운드에서 완료한다")
    void upload_asyncProcessingReturnsImmediately() throws InterruptedException {
        ReflectionTestUtils.setField(documentService, "asyncProcessingEnabled", true);
        when(fastApiClient.uploadDocument(any(Resource.class), eq("async.pdf"), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenAnswer(invocation -> {
                    Thread.sleep(100);
                    return new FastApiUploadResponse("success", "async.pdf", 5);
                });
        MockMultipartFile file = new MockMultipartFile(
                "file", "async.pdf", "application/pdf", PDF_BYTES
        );

        DocumentUploadResponse response = documentService.upload(file, ADMIN_USERNAME);

        assertEquals(DocumentProcessingStatus.PROCESSING, response.getProcessingStatus());
        assertEquals(0, response.getChunkCount());
        assertNull(response.getProcessingDurationMs());

        Document completed = waitForStatus(response.getDocumentId(), DocumentProcessingStatus.READY);
        assertEquals(5, completed.getChunkCount());
        assertNotNull(completed.getProcessingDurationMs());
    }

    @Test
    @DisplayName("문서 업로드 - 존재하지 않는 카테고리는 CATEGORY_NOT_FOUND 예외를 반환한다")
    void upload_missingCategoryThrowsException() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "report.pdf", "application/pdf", PDF_BYTES
        );

        CustomException ex = assertThrows(CustomException.class,
                () -> documentService.upload(file, 99999L, ADMIN_USERNAME));
        assertEquals(ErrorCode.CATEGORY_NOT_FOUND, ex.getErrorCode());
        verify(fastApiClient, never()).uploadDocument(any(MultipartFile.class), anyLong(), any(FastApiDocumentMetadata.class));
    }

    @Test
    @DisplayName("문서 업로드 - 브라우저 MIME이 octet-stream인 HWP도 파일 서명이 맞으면 받고 MIME은 형식 표 값으로 저장한다")
    void upload_hwpWithOctetStreamMimeIsAccepted() {
        when(fastApiClient.uploadDocument(any(MultipartFile.class), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenReturn(new FastApiUploadResponse("success", "notice.hwp", 3));
        MockMultipartFile file = new MockMultipartFile(
                "file", "notice.hwp", "application/octet-stream", HWP_BYTES
        );

        DocumentUploadResponse response = documentService.upload(file, ADMIN_USERNAME);

        Document uploaded = documentRepository.findById(response.getDocumentId()).orElseThrow();
        assertEquals(3, uploaded.getChunkCount());
        assertEquals("application/x-hwp", uploaded.getMimeType());
    }

    @Test
    @DisplayName("문서 업로드 - 확장자와 파일 내용이 다르면 INVALID_FILE_TYPE 예외를 반환하고 AI 서버를 부르지 않는다")
    void upload_extensionAndContentMismatchThrowsException() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "notice.hwp", "application/x-hwp", PDF_BYTES
        );

        CustomException ex = assertThrows(CustomException.class,
                () -> documentService.upload(file, ADMIN_USERNAME));
        assertEquals(ErrorCode.INVALID_FILE_TYPE, ex.getErrorCode());
        verify(fastApiClient, never()).uploadDocument(any(MultipartFile.class), anyLong(), any(FastApiDocumentMetadata.class));
    }

    @Test
    @DisplayName("문서 업로드 - 같은 파일을 다시 올리면 409와 기존 문서를 알리고 AI 서버를 부르지 않는다")
    void upload_duplicateFileThrowsConflictWithExistingDocument() {
        when(fastApiClient.uploadDocument(any(MultipartFile.class), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenReturn(new FastApiUploadResponse("success", "report.pdf", 7));
        DocumentUploadResponse first = documentService.upload(
                new MockMultipartFile("file", "report.pdf", "application/pdf", PDF_BYTES), ADMIN_USERNAME);

        DuplicateDocumentException ex = assertThrows(DuplicateDocumentException.class, () -> documentService.upload(
                new MockMultipartFile("file", "다른 이름.pdf", "application/pdf", PDF_BYTES), ADMIN_USERNAME));

        assertEquals(ErrorCode.DUPLICATE_DOCUMENT, ex.getErrorCode());
        assertEquals(first.getDocumentId(), ex.getExisting().documentId());
        assertEquals("report.pdf", ex.getExisting().originalName());
        verify(fastApiClient, times(1)).uploadDocument(any(MultipartFile.class), anyLong(), any(FastApiDocumentMetadata.class));
    }

    @Test
    @DisplayName("문서 업로드 - 실패한 문서와 같은 파일은 다시 올릴 수 있다")
    void upload_failedDocumentDoesNotBlockSameFile() {
        when(fastApiClient.uploadDocument(any(MultipartFile.class), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenReturn(new FastApiUploadResponse("success", "report.pdf", 4));
        Document failed = Document.create(admin, null, "failed.pdf", "report.pdf", 100L, "application/pdf",
                DocumentSource.EMPTY, sha256(PDF_BYTES));
        failed.failProcessing(10L, "AI 서버 문서 처리 중 오류가 발생했습니다.");
        documentRepository.save(failed);

        DocumentUploadResponse response = documentService.upload(
                new MockMultipartFile("file", "report.pdf", "application/pdf", PDF_BYTES), ADMIN_USERNAME);

        assertEquals(4, response.getChunkCount());
    }

    @Test
    @DisplayName("문서 업로드 - 검색 제외를 AI 서버 메타데이터로 넘긴다")
    void upload_searchExcludedSentToFastApi() {
        when(fastApiClient.uploadDocument(any(MultipartFile.class), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenReturn(new FastApiUploadResponse("success", "notice.hwp", 2));

        documentService.upload(new MockMultipartFile("file", "notice.hwp", "application/octet-stream", HWP_BYTES),
                null, DocumentSource.EMPTY, DocumentOrigin.EMPTY, new DocumentEdition("모집요강", true), ADMIN_USERNAME);

        ArgumentCaptor<FastApiDocumentMetadata> metadata = ArgumentCaptor.forClass(FastApiDocumentMetadata.class);
        verify(fastApiClient).uploadDocument(any(MultipartFile.class), anyLong(), metadata.capture());
        assertTrue(metadata.getValue().searchExcluded());
    }

    @Test
    @DisplayName("문서 업로드 - 출처 정보와 카테고리를 DB에 저장하고 AI 서버 메타데이터로 넘긴다")
    void upload_sourceInfoSavedAndSentToFastApi() {
        when(fastApiClient.uploadDocument(any(MultipartFile.class), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenReturn(new FastApiUploadResponse("success", "notice.hwp", 2));
        Category category = categoryRepository.save(Category.create("학사"));
        DocumentSource source = DocumentSource.of(
                "www/bbs/11/1/a2", "https://www.example.ac.kr/notice/1", "2026-08-01", 2026);

        DocumentUploadResponse response = documentService.upload(
                new MockMultipartFile("file", "notice.hwp", "application/octet-stream", HWP_BYTES),
                category.getId(), source, ADMIN_USERNAME);

        Document saved = documentRepository.findById(response.getDocumentId()).orElseThrow();
        assertEquals(source, saved.getSource());
        assertEquals(64, saved.getContentSha256().length());
        ArgumentCaptor<FastApiDocumentMetadata> metadata = ArgumentCaptor.forClass(FastApiDocumentMetadata.class);
        verify(fastApiClient).uploadDocument(any(MultipartFile.class), eq(response.getDocumentId()), metadata.capture());
        assertEquals(new FastApiDocumentMetadata("www/bbs/11/1/a2", "https://www.example.ac.kr/notice/1",
                LocalDate.of(2026, 8, 1), 2026, category.getId(), "학사", false), metadata.getValue());
        DocumentListResponse listed = documentService.list().stream()
                .filter(document -> document.getId().equals(response.getDocumentId()))
                .findFirst()
                .orElseThrow();
        assertEquals(2026, listed.getAcademicYear());
        assertEquals("https://www.example.ac.kr/notice/1", listed.getSourceUrl());
    }

    @Test
    @DisplayName("비동기 업로드 - AI 서버가 읽을 수 없다고 거절하면 그 이유를 남기고 진행률 메시지로 보인다")
    void upload_asyncUnreadableDocumentRecordsReason() throws InterruptedException {
        ReflectionTestUtils.setField(documentService, "asyncProcessingEnabled", true);
        String reason = "암호가 걸렸거나 배포용으로 저장된 HWP 문서는 읽을 수 없습니다.";
        when(fastApiClient.uploadDocument(any(Resource.class), eq("secret.hwp"), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenThrow(new CustomException(ErrorCode.DOCUMENT_UNREADABLE, reason));

        DocumentUploadResponse response = documentService.upload(
                new MockMultipartFile("file", "secret.hwp", "application/octet-stream", HWP_BYTES), ADMIN_USERNAME);

        Document failed = waitForStatus(response.getDocumentId(), DocumentProcessingStatus.FAILED);
        assertEquals(reason, failed.getProcessingError());
        assertEquals(reason, documentService.progress(response.getDocumentId()).getMessage());
    }

    @Test
    @DisplayName("비동기 업로드 - 예상하지 못한 오류의 내부 글은 실패 이유에 넣지 않는다")
    void upload_asyncUnexpectedFailureHidesInternalMessage() throws InterruptedException {
        ReflectionTestUtils.setField(documentService, "asyncProcessingEnabled", true);
        when(fastApiClient.uploadDocument(any(Resource.class), eq("crash.pdf"), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenThrow(new IllegalStateException("NullPointer at com.documind.internal"));

        DocumentUploadResponse response = documentService.upload(
                new MockMultipartFile("file", "crash.pdf", "application/pdf", PDF_BYTES), ADMIN_USERNAME);

        Document failed = waitForStatus(response.getDocumentId(), DocumentProcessingStatus.FAILED);
        assertFalse(failed.getProcessingError().contains("com.documind"));
        assertTrue(failed.getProcessingError().contains("AI 서버"));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("문서 업로드 - 허용하지 않는 파일 형식은 INVALID_FILE_TYPE 예외를 반환한다")
    void upload_invalidMimeTypeThrowsException() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "image.png", "image/png", new byte[10]
        );

        CustomException ex = assertThrows(CustomException.class,
                () -> documentService.upload(file, ADMIN_USERNAME));
        assertEquals(ErrorCode.INVALID_FILE_TYPE, ex.getErrorCode());
    }

    private Document waitForStatus(Long documentId, DocumentProcessingStatus expectedStatus) throws InterruptedException {
        for (int i = 0; i < 40; i++) {
            Document document = documentRepository.findById(documentId).orElseThrow();
            if (document.getProcessingStatus() == expectedStatus) {
                return document;
            }
            Thread.sleep(50);
        }
        fail("문서 상태가 제한 시간 안에 " + expectedStatus + "(으)로 바뀌지 않았습니다.");
        throw new IllegalStateException("unreachable");
    }

    @Test
    @DisplayName("카테고리 생성 - 이름이 저장되고 응답에 반환된다")
    void categoryCreate_success() {
        // @AllArgsConstructor를 사용해 리플렉션 없이 직접 생성
        CategoryCreateRequest req = new CategoryCreateRequest("기술문서");

        CategoryResponse result = categoryService.create(req);

        assertEquals("기술문서", result.getName());
        assertNotNull(result.getId());
        assertNotNull(result.getCreatedAt());
    }

    @Test
    @DisplayName("카테고리 생성 - 중복 이름은 CATEGORY_ALREADY_EXISTS 예외를 반환한다")
    void categoryCreate_duplicateNameThrowsException() {
        categoryRepository.save(Category.create("정책문서"));

        CategoryCreateRequest req = new CategoryCreateRequest("정책문서");

        CustomException ex = assertThrows(CustomException.class,
                () -> categoryService.create(req));
        assertEquals(ErrorCode.CATEGORY_ALREADY_EXISTS, ex.getErrorCode());
    }

    @Test
    @DisplayName("카테고리 목록 조회 - 이름 오름차순으로 반환한다")
    void categoryList_orderedByNameAsc() {
        categoryRepository.save(Category.create("인사문서"));
        categoryRepository.save(Category.create("기술문서"));
        categoryRepository.save(Category.create("재무문서"));

        List<CategoryResponse> result = categoryService.list();

        assertEquals("기술문서", result.get(0).getName());
        assertEquals("인사문서", result.get(1).getName());
        assertEquals("재무문서", result.get(2).getName());
    }

    @Test
    @DisplayName("카테고리 목록 조회 - 카테고리가 없으면 빈 목록을 반환한다")
    void categoryList_emptyReturnsEmptyList() {
        List<CategoryResponse> result = categoryService.list();
        assertTrue(result.isEmpty());
    }
}

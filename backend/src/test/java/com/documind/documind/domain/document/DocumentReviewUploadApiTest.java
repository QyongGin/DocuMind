package com.documind.documind.domain.document;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.change.DocumentChange;
import com.documind.documind.domain.document.change.DocumentChangeItem;
import com.documind.documind.domain.document.change.DocumentChangeItemRepository;
import com.documind.documind.domain.document.change.DocumentChangeRepository;
import com.documind.documind.domain.document.notes.NotesLedger;
import com.documind.documind.domain.document.notes.NotesLedgerRepository;
import com.documind.documind.domain.document.review.DocumentReview;
import com.documind.documind.domain.document.review.DocumentReviewRepository;
import com.documind.documind.global.auth.JwtProvider;
import com.documind.documind.global.exception.CustomException;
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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.FileSystemUtils;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 검토 모드 업로드(#349): 관리자 화면에서 올린 문서는 원본을 남기고 검토 대기와 검색 제외로 색인한다.
 * 업로드 도구의 대량 업로드(review=false)는 지금 동작 그대로이고 묶음 값만 AI 서버에 더 보낸다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DocumentReviewUploadApiTest {

    private static final byte[] PDF_BYTES = Arrays.copyOf("%PDF-1.4\n가나대학".getBytes(StandardCharsets.UTF_8), 64);
    private static final byte[] OTHER_PDF_BYTES = Arrays.copyOf("%PDF-1.4\n다른 파일".getBytes(StandardCharsets.UTF_8), 64);
    private static final String FILE_NAME = "가나대학_2026학년도_장학금_안내.pdf";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private DocumentReviewRepository documentReviewRepository;

    @Autowired
    private NotesLedgerRepository notesLedgerRepository;

    @Autowired
    private DocumentChangeRepository documentChangeRepository;

    @Autowired
    private DocumentChangeItemRepository documentChangeItemRepository;

    @Autowired
    private DocumentService documentService;

    @Autowired
    private DocumentFileStorage documentFileStorage;

    @Autowired
    private JwtProvider jwtProvider;

    @MockitoBean
    private FastApiClient fastApiClient;

    private User admin;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(documentService, "asyncProcessingEnabled", false);
        admin = userRepository.save(User.create("admin", "encoded-password", User.Role.ADMIN));
        when(fastApiClient.uploadDocument(any(MultipartFile.class), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenReturn(new FastApiUploadResponse("success", FILE_NAME, 3));
    }

    @AfterEach
    void tearDown() throws Exception {
        FileSystemUtils.deleteRecursively(documentFileStorage.root());
        documentChangeItemRepository.deleteAll();
        documentReviewRepository.deleteAll();
        notesLedgerRepository.deleteAll();
        documentChangeRepository.deleteAll();
        documentRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    @DisplayName("검토 모드 업로드 - 원본을 남기고 검토 대기, 검색 제외, 묶음 값 없이 저장하고 묶음 값은 열린 검토의 초안에 둔다")
    void reviewUpload_storesOriginalAndWaitsForReview() throws Exception {
        mockMvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", FILE_NAME, "application/pdf", PDF_BYTES))
                        .param("review", "true")
                        .param("groupKey", "가나대학 장학금 안내")
                        .param("academicYear", "2026")
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewStatus", is("PENDING")))
                .andExpect(jsonPath("$.data.hasStoredFile", is(true)));

        Document saved = documentRepository.findAll().get(0);
        assertEquals(DocumentReviewStatus.PENDING, saved.getReviewStatus());
        assertTrue(saved.isSearchExcluded());
        assertNull(saved.getGroupKey());
        assertEquals(2026, saved.getAcademicYear());
        assertEquals(saved.getId() + "/" + saved.getFileName(), saved.getStoredFilePath());
        Path stored = documentFileStorage.resolve(saved.getStoredFilePath());
        assertArrayEquals(PDF_BYTES, Files.readAllBytes(stored));

        DocumentReview review = documentReviewRepository
                .findByDocumentIdAndState(saved.getId(), DocumentReview.State.OPEN).orElseThrow();
        assertEquals("{\"groupKey\":\"가나대학 장학금 안내\"}", review.getDraftJson());
        assertEquals(DocumentReview.CandidatesStatus.NONE, review.getCandidatesStatus());

        ArgumentCaptor<FastApiDocumentMetadata> metadata = ArgumentCaptor.forClass(FastApiDocumentMetadata.class);
        verify(fastApiClient).uploadDocument(any(MultipartFile.class), anyLong(), metadata.capture());
        assertTrue(metadata.getValue().searchExcluded());
        assertNull(metadata.getValue().groupKey());
        assertNull(metadata.getValue().notesLedgerJson());
    }

    @Test
    @DisplayName("검토 모드 업로드 - 묶음 값을 보내지 않으면 초안 없이 열린 검토만 만든다")
    void reviewUpload_withoutGroupKeyOpensEmptyReview() throws Exception {
        mockMvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", FILE_NAME, "application/pdf", PDF_BYTES))
                        .param("review", "true")
                        .header("Authorization", bearer()))
                .andExpect(status().isOk());

        Document saved = documentRepository.findAll().get(0);
        DocumentReview review = documentReviewRepository
                .findByDocumentIdAndState(saved.getId(), DocumentReview.State.OPEN).orElseThrow();
        assertNull(review.getDraftJson());
        assertEquals(0, review.getDraftVersion());
    }

    @Test
    @DisplayName("검토 모드 업로드 - AI 서버가 실패해 DB가 롤백되면 남긴 원본도 지운다")
    void reviewUpload_rollbackDeletesStoredOriginal() throws Exception {
        when(fastApiClient.uploadDocument(any(MultipartFile.class), anyLong(), any(FastApiDocumentMetadata.class)))
                .thenThrow(new CustomException(ErrorCode.FASTAPI_UNAVAILABLE));

        mockMvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", FILE_NAME, "application/pdf", PDF_BYTES))
                        .param("review", "true")
                        .header("Authorization", bearer()))
                .andExpect(status().isServiceUnavailable());

        assertTrue(documentRepository.findAll().isEmpty());
        try (var files = Files.list(documentFileStorage.root())) {
            assertTrue(files.findAny().isEmpty(), "롤백된 문서의 원본 폴더가 남았다");
        }
    }

    @Test
    @DisplayName("일반 업로드 - 원본을 남기지 않고 검토 상태 없이 저장하며, 묶음 값은 DB와 AI 서버에 함께 넘긴다")
    void plainUpload_keepsCurrentBehaviorAndSendsGroupKey() throws Exception {
        mockMvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", FILE_NAME, "application/pdf", PDF_BYTES))
                        .param("groupKey", "가나대학 장학금 안내")
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewStatus", nullValue()))
                .andExpect(jsonPath("$.data.hasStoredFile", is(false)));

        Document saved = documentRepository.findAll().get(0);
        assertNull(saved.getReviewStatus());
        assertFalse(saved.isSearchExcluded());
        assertEquals("가나대학 장학금 안내", saved.getGroupKey());
        assertFalse(saved.hasStoredFile());
        assertTrue(documentReviewRepository.findAll().isEmpty());

        ArgumentCaptor<FastApiDocumentMetadata> metadata = ArgumentCaptor.forClass(FastApiDocumentMetadata.class);
        verify(fastApiClient).uploadDocument(any(MultipartFile.class), anyLong(), metadata.capture());
        assertEquals("가나대학 장학금 안내", metadata.getValue().groupKey());
        assertFalse(metadata.getValue().searchExcluded());
    }

    @Test
    @DisplayName("원본 붙이기 - 내용 해시가 같은 파일만 받아 보관하고, 다른 파일은 400 ORIGINAL_FILE_MISMATCH")
    void attachOriginal_acceptsOnlySameContent() throws Exception {
        mockMvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", FILE_NAME, "application/pdf", PDF_BYTES))
                        .header("Authorization", bearer()))
                .andExpect(status().isOk());
        Long documentId = documentRepository.findAll().get(0).getId();

        mockMvc.perform(multipart("/api/admin/documents/{id}/file", documentId)
                        .file(new MockMultipartFile("file", "다른이름.pdf", "application/pdf", OTHER_PDF_BYTES))
                        .header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("ORIGINAL_FILE_MISMATCH")))
                .andExpect(jsonPath("$.message", is("올린 파일이 이 문서의 원본과 달라요.")));
        assertFalse(documentRepository.findById(documentId).orElseThrow().hasStoredFile());

        mockMvc.perform(multipart("/api/admin/documents/{id}/file", documentId)
                        .file(new MockMultipartFile("file", "다른이름.pdf", "application/pdf", PDF_BYTES))
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.documentId", is(documentId.intValue())))
                .andExpect(jsonPath("$.data.hasStoredFile", is(true)));

        Document saved = documentRepository.findById(documentId).orElseThrow();
        assertEquals(documentId + "/" + saved.getFileName(), saved.getStoredFilePath());
        assertArrayEquals(PDF_BYTES, Files.readAllBytes(documentFileStorage.resolve(saved.getStoredFilePath())));
    }

    @Test
    @DisplayName("원본 붙이기 - 없는 문서는 404, 지원하지 않는 형식은 400")
    void attachOriginal_rejectsMissingDocumentAndInvalidType() throws Exception {
        mockMvc.perform(multipart("/api/admin/documents/{id}/file", 987654L)
                        .file(new MockMultipartFile("file", FILE_NAME, "application/pdf", PDF_BYTES))
                        .header("Authorization", bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code", is("DOCUMENT_NOT_FOUND")));

        mockMvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", FILE_NAME, "application/pdf", PDF_BYTES))
                        .header("Authorization", bearer()))
                .andExpect(status().isOk());
        Long documentId = documentRepository.findAll().get(0).getId();
        mockMvc.perform(multipart("/api/admin/documents/{id}/file", documentId)
                        .file(new MockMultipartFile("file", "가나대학.exe", "application/octet-stream", PDF_BYTES))
                        .header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is("INVALID_FILE_TYPE")));
    }

    @Test
    @DisplayName("문서 목록 - 검토 상태, 묶음, 검색 제외, 대표, 원본, 대장, 최근 반영 상태를 싣는다")
    void list_includesReviewFields() throws Exception {
        mockMvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", FILE_NAME, "application/pdf", PDF_BYTES))
                        .param("review", "true")
                        .header("Authorization", bearer()))
                .andExpect(status().isOk());
        mockMvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", "가나대학_학사일정.pdf", "application/pdf", OTHER_PDF_BYTES))
                        .param("groupKey", "가나대학 학사일정")
                        .header("Authorization", bearer()))
                .andExpect(status().isOk());
        Long plainId = documentRepository.findAll().stream()
                .filter(document -> document.getReviewStatus() == null).findFirst().orElseThrow().getId();
        notesLedgerRepository.save(NotesLedger.of(plainId, true, false, NotesLedger.Origin.IMPORTED, null));
        DocumentChange first = documentChangeRepository.save(
                DocumentChange.start(DocumentChange.Kind.IMPORT, DocumentChange.Method.DB_ONLY, "{}", admin.getId()));
        first.markApplied();
        documentChangeRepository.save(first);
        DocumentChange second = documentChangeRepository.save(
                DocumentChange.start(DocumentChange.Kind.MOVE, DocumentChange.Method.METADATA, "{}", admin.getId()));
        documentChangeItemRepository.save(DocumentChangeItem.of(first.getId(), plainId,
                DocumentChangeItem.Field.NOTES_LEDGER, null, "{}", DocumentChangeItem.IndexStatus.SKIPPED));
        documentChangeItemRepository.save(DocumentChangeItem.of(second.getId(), plainId,
                DocumentChangeItem.Field.GROUP_KEY, "가", "나", DocumentChangeItem.IndexStatus.PENDING));
        documentChangeItemRepository.save(DocumentChangeItem.of(second.getId(), plainId,
                DocumentChangeItem.Field.YEAR_PRIMARY, "false", "false", DocumentChangeItem.IndexStatus.SKIPPED));

        mockMvc.perform(get("/api/documents").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id", is(plainId.intValue())))
                .andExpect(jsonPath("$.data[0].reviewStatus", nullValue()))
                .andExpect(jsonPath("$.data[0].groupKey", is("가나대학 학사일정")))
                .andExpect(jsonPath("$.data[0].searchExcluded", is(false)))
                .andExpect(jsonPath("$.data[0].yearPrimary", is(false)))
                .andExpect(jsonPath("$.data[0].hasStoredFile", is(false)))
                .andExpect(jsonPath("$.data[0].notesLedger", is("REVIEWED")))
                .andExpect(jsonPath("$.data[0].notesLedgerMissing", nullValue()))
                .andExpect(jsonPath("$.data[0].lastChangeStatus", is("APPLYING")))
                .andExpect(jsonPath("$.data[1].reviewStatus", is("PENDING")))
                .andExpect(jsonPath("$.data[1].groupKey", nullValue()))
                .andExpect(jsonPath("$.data[1].searchExcluded", is(true)))
                .andExpect(jsonPath("$.data[1].hasStoredFile", is(true)))
                .andExpect(jsonPath("$.data[1].notesLedger", is("NONE")))
                .andExpect(jsonPath("$.data[1].lastChangeStatus", nullValue()));
    }

    private String bearer() {
        return "Bearer " + jwtProvider.generateToken(admin.getUsername(), admin.getRole().name(), admin.getId());
    }
}

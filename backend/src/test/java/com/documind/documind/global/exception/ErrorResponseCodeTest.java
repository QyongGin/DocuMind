package com.documind.documind.global.exception;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentService;
import com.documind.documind.domain.document.DocumentSource;
import com.documind.documind.global.auth.JwtProvider;
import com.documind.documind.global.common.ApiResponse;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentMetadata;
import com.documind.documind.global.infra.fastapi.FastApiUploadResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClientException;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 실패 응답의 오류 코드(#349): 기존 칸(success, data, message)은 글자까지 그대로 두고 code와 선택 칸 detail만 더한다.
 * 성공 응답과 detail 없는 실패 응답에는 그 열쇠가 생기지 않아야 기존 화면과 업로드 도구가 깨지지 않는다.
 * 응답 JSON의 칸 순서는 Spring MVC의 Jackson 설정(이름 순)을 따른다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ErrorResponseCodeTest {

    private static final byte[] PDF_BYTES = Arrays.copyOf("%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII), 64);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private DocumentService documentService;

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
                .thenReturn(new FastApiUploadResponse("success", "report.pdf", 3));
    }

    @AfterEach
    void tearDown() {
        documentRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    @DisplayName("성공 응답 - JSON이 지금과 글자까지 같고 code, detail 열쇠가 없다")
    void success_hasNoCodeOrDetail() throws Exception {
        mockMvc.perform(get("/api/documents").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"data\":[],\"message\":null,\"success\":true}"));
    }

    @Test
    @DisplayName("CustomException 실패 - 기존 칸은 그대로이고 code가 실리며 detail은 없다")
    void customException_addsCodeOnly() throws Exception {
        mockMvc.perform(get("/api/documents/{id}/progress", 987654L).header("Authorization", bearer()))
                .andExpect(status().isNotFound())
                .andExpect(content().string(
                        "{\"code\":\"DOCUMENT_NOT_FOUND\",\"data\":null,\"message\":\"문서를 찾을 수 없습니다.\",\"success\":false}"));
    }

    @Test
    @DisplayName("CustomException 실패 - 바꾼 메시지도 그대로 싣는다")
    void customException_keepsCustomMessage() throws Exception {
        mockMvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", "report.pdf", "application/pdf", PDF_BYTES))
                        .param("sourcePostedAt", "2026/08/01")
                        .header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success", is(false)))
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.code", is("INVALID_DOCUMENT_SOURCE")))
                .andExpect(jsonPath("$.detail").doesNotExist());
    }

    @Test
    @DisplayName("같은 파일 409 - data의 기존 문서와 message는 그대로이고 code DUPLICATE_DOCUMENT가 더해진다")
    void duplicate_keepsDataAndAddsCode() throws Exception {
        Document existing = documentRepository.save(Document.create(admin, null, "a.pdf", "report.pdf", 64L,
                "application/pdf", DocumentSource.EMPTY, sha256(PDF_BYTES)));

        mockMvc.perform(multipart("/api/documents")
                        .file(new MockMultipartFile("file", "copy.pdf", "application/pdf", PDF_BYTES))
                        .header("Authorization", bearer()))
                .andExpect(status().isConflict())
                .andExpect(content().string("{\"code\":\"DUPLICATE_DOCUMENT\",\"data\":{\"documentId\":" + existing.getId()
                        + ",\"originalName\":\"report.pdf\"},\"message\":\"이미 올린 문서입니다: report.pdf\","
                        + "\"success\":false}"));
    }

    @Test
    @DisplayName("AI 서버 호출 실패 - 기존 메시지에 code FASTAPI_UPLOAD_FAILED가 더해진다")
    void restClientException_addsCode() throws Exception {
        Document document = documentRepository.save(Document.create(admin, null, "a.pdf", "report.pdf", 64L,
                "application/pdf", DocumentSource.EMPTY, "c".repeat(64)));
        when(fastApiClient.listDocumentChunks(document.getId())).thenThrow(new RestClientException("연결 끊김"));

        mockMvc.perform(get("/api/documents/{id}/chunks", document.getId()).header("Authorization", bearer()))
                .andExpect(status().isInternalServerError())
                .andExpect(content().string("{\"code\":\"FASTAPI_UPLOAD_FAILED\",\"data\":null,"
                        + "\"message\":\"AI 서버 문서 처리 중 오류가 발생했습니다.\",\"success\":false}"));
    }

    @Test
    @DisplayName("detail을 준 CustomException - code와 detail이 함께 실린다")
    void customExceptionWithDetail_addsDetail() {
        CustomException exception = new CustomException(ErrorCode.REVIEW_INVALID, "검토 값이 올바르지 않아요.",
                Map.of("field", "academicYear"));

        ApiResponse<Void> body = new GlobalExceptionHandler().handleCustomException(exception).getBody();

        assertEquals("REVIEW_INVALID", body.getCode());
        assertEquals(Map.of("field", "academicYear"), body.getDetail());
        assertEquals("검토 값이 올바르지 않아요.", body.getMessage());
        assertNull(body.getData());
    }

    private static String sha256(byte[] bytes) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private String bearer() {
        return "Bearer " + jwtProvider.generateToken(admin.getUsername(), admin.getRole().name(), admin.getId());
    }
}

package com.documind.documind.domain.document;

import com.documind.documind.global.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 문서 원본 파일 API(#349). {@code /api/admin/**}라 ADMIN만 부를 수 있다(SecurityConfig).
 */
@RestController
@RequestMapping("/api/admin/documents")
@RequiredArgsConstructor
public class DocumentFileController {

    private final DocumentService documentService;

    /**
     * POST /api/admin/documents/{id}/file — 원본이 서버에 없는 문서에 원본을 붙인다.
     * 내용 해시가 문서의 해시와 같은 파일만 받고, 다시 색인하지 않는다.
     *
     * @param id   문서 PK
     * @param file 원본 파일(multipart {@code file})
     * @return 문서 번호와 원본 보관 여부
     */
    @PostMapping("/{id}/file")
    public ResponseEntity<ApiResponse<DocumentFileResponse>> attachOriginal(
            @PathVariable Long id,
            @RequestParam("file") MultipartFile file
    ) {
        return ResponseEntity.ok(ApiResponse.success(documentService.attachOriginal(id, file)));
    }
}

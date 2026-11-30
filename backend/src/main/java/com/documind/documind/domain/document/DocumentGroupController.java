package com.documind.documind.domain.document;

import com.documind.documind.global.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 이미 올린 문서의 묶음 값(같은 종류 문서의 여러 해 판)을 채우는 관리자 API(#299).
 * 경로가 /api/admin 아래라 ADMIN만 부른다(SecurityConfig).
 */
@RestController
@RequestMapping("/api/admin/documents/groups")
@RequiredArgsConstructor
public class DocumentGroupController {

    private final DocumentService documentService;

    /**
     * PUT /api/admin/documents/groups — 대장 ID별 묶음 값으로 살아 있는 문서를 채운다. 다시 색인하지 않는다.
     *
     * @param updates 대장 ID별 묶음 값(한 번에 1,000개까지)
     * @return 바꾼 문서 수와 살아 있는 문서가 없는 대장 ID
     */
    @PutMapping
    public ResponseEntity<ApiResponse<DocumentOriginUpdateResponse>> update(
            @RequestBody List<DocumentGroupUpdateRequest> updates) {
        return ResponseEntity.ok(ApiResponse.success(documentService.updateGroups(updates)));
    }
}

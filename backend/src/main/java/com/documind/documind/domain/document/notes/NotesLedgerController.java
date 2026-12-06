package com.documind.documind.domain.document.notes;

import com.documind.documind.global.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 주석 대장 API(#349). {@code /api/admin/**}라 ADMIN만 부를 수 있다(SecurityConfig).
 */
@RestController
@RequestMapping("/api/admin/notes-ledgers")
@RequiredArgsConstructor
public class NotesLedgerController {

    private final NotesLedgerImportService notesLedgerImportService;

    /**
     * PUT /api/admin/notes-ledgers — 지금 주석 대장 파일을 DB로 넣는다(도구 전용). 다시 색인하지 않는다.
     *
     * @param request  넣을 대장(1~200문서)
     * @param username 부른 관리자 계정명
     * @return 반영 기록 번호, 넣은 문서 수와 줄 수, 없는 문서 번호
     */
    @PutMapping
    public ResponseEntity<ApiResponse<NotesLedgerImportResponse>> importLedgers(
            @RequestBody NotesLedgerImportRequest request,
            @AuthenticationPrincipal String username
    ) {
        return ResponseEntity.ok(ApiResponse.success(notesLedgerImportService.importLedgers(request, username)));
    }
}

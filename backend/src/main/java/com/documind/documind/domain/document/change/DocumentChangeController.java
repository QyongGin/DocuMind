package com.documind.documind.domain.document.change;

import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.global.common.ApiResponse;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 반영 기록 조회와 색인 맞추기 관리자 API(#350). 경로가 /api/admin 아래라 ADMIN만 부른다(SecurityConfig).
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class DocumentChangeController {

    private final DocumentChangeService changeService;
    private final UserRepository userRepository;

    /**
     * GET /api/admin/changes/{id} — 반영 하나와 문서별 전후 값.
     *
     * @param id 반영 번호
     * @return 반영 기록
     */
    @GetMapping("/changes/{id}")
    public ResponseEntity<ApiResponse<DocumentChangeResponse>> find(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(changeService.find(id)));
    }

    /**
     * POST /api/admin/index-sync — 색인을 지금 DB 값에 맞춘다. 색인은 뒤에서 넣고 202를 돌려준다.
     *
     * @param request  문서 번호(1~200개)
     * @param username 요청한 관리자 아이디
     * @return 반영 번호와 상태
     */
    @PostMapping("/index-sync")
    public ResponseEntity<ApiResponse<ChangeStarted>> syncIndex(@Valid @RequestBody IndexSyncRequest request,
                                                                @AuthenticationPrincipal String username) {
        Long userId = userRepository.findByUsername(username)
                .orElseThrow(() -> new CustomException(ErrorCode.USER_NOT_FOUND)).getId();
        ChangeResult result = changeService.syncIndex(request.documentIds(), userId);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.success(new ChangeStarted(result.changeId(), result.status(), result.method())));
    }

    /**
     * 색인 맞추기 요청.
     *
     * @param documentIds 문서 번호(1~200개, 겹치지 않게)
     */
    public record IndexSyncRequest(@NotNull @Size(min = 1, max = 200) List<@NotNull Long> documentIds) {
    }

    /**
     * 시작한 반영.
     *
     * @param changeId 반영 번호
     * @param status   지금 상태
     * @param method   서버가 고른 방법
     */
    public record ChangeStarted(Long changeId, DocumentChange.Status status, DocumentChange.Method method) {
    }
}

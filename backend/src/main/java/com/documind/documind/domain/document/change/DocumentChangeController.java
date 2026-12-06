package com.documind.documind.domain.document.change;

import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.global.common.ApiResponse;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 반영 기록 조회, 되돌리기, 색인 맞추기 관리자 API(#350, #351). 경로가 /api/admin 아래라 ADMIN만 부른다(SecurityConfig).
 */
@RestController
@Validated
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
     * GET /api/admin/changes — 반영 목록(최신순, 항목 없이).
     *
     * @param documentId 그 문서를 건드린 반영만. 없으면 거르지 않음
     * @param groupKey   그 묶음의 반영만. 비었으면 거르지 않음
     * @param page       쪽 번호(0부터)
     * @param size       쪽 크기(1~100)
     * @return 반영 한 쪽
     */
    @GetMapping("/changes")
    public ResponseEntity<ApiResponse<DocumentChangeListResponse>> list(
            @RequestParam(required = false) Long documentId,
            @RequestParam(required = false) String groupKey,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        String group = groupKey == null || groupKey.isBlank() ? null : groupKey.trim();
        return ResponseEntity.ok(ApiResponse.success(changeService.list(documentId, group, page, size)));
    }

    /**
     * POST /api/admin/changes/{id}/revert — 반영 하나를 되돌린다. 색인은 뒤에서 넣고 202를 돌려준다.
     *
     * @param id       되돌릴 반영 번호
     * @param username 요청한 관리자 아이디
     * @return 새 반영 번호, 상태, 되돌린 반영 번호
     */
    @PostMapping("/changes/{id}/revert")
    public ResponseEntity<ApiResponse<RevertStarted>> revert(@PathVariable Long id,
                                                             @AuthenticationPrincipal String username) {
        ChangeResult result = changeService.revert(id, userId(username));
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.success(new RevertStarted(result.changeId(), result.status(), id)));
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
        ChangeResult result = changeService.syncIndex(request.documentIds(), userId(username));
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.success(new ChangeStarted(result.changeId(), result.status(), result.method())));
    }

    private Long userId(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new CustomException(ErrorCode.USER_NOT_FOUND)).getId();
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

    /**
     * 시작한 되돌리기.
     *
     * @param changeId        새 반영(REVERT) 번호
     * @param status          지금 상태
     * @param revertsChangeId 되돌린 반영 번호
     */
    public record RevertStarted(Long changeId, DocumentChange.Status status, Long revertsChangeId) {
    }
}

package com.documind.documind.domain.document.group;

import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.change.ChangePreview;
import com.documind.documind.domain.document.change.ChangeResult;
import com.documind.documind.domain.document.change.DocumentChange;
import com.documind.documind.global.common.ApiResponse;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 묶음 관리 관리자 API(#366, 6-3절 10~13번). 경로가 /api/admin 아래라 ADMIN만 부른다(SecurityConfig).
 */
@RestController
@Validated
@RequestMapping("/api/admin/document-groups")
@RequiredArgsConstructor
public class GroupManagementController {

    private final DocumentGroupService groupService;
    private final GroupChangeService changeService;
    private final UserRepository userRepository;

    /**
     * GET /api/admin/document-groups — 묶음 목록(문서 수 많은 순).
     *
     * @param q    묶음 이름 부분 일치. 비었으면 모두
     * @param page 쪽 번호(0부터)
     * @param size 쪽 크기(1~200)
     * @return 묶음 수와 한 쪽
     */
    @GetMapping
    public ResponseEntity<ApiResponse<GroupListResponse>> list(@RequestParam(required = false) String q,
                                                               @RequestParam(defaultValue = "0") @Min(0) int page,
                                                               @RequestParam(defaultValue = "50") @Min(1) @Max(200)
                                                               int size) {
        return ResponseEntity.ok(ApiResponse.success(groupService.list(q, page, size)));
    }

    /**
     * GET /api/admin/document-groups/detail?groupKey= — 묶음 하나(이름에 /가 들 수 있어 쿼리로 받는다).
     *
     * @param groupKey 묶음 값
     * @return 문서, 해마다 대표, 해 탭 수
     */
    @GetMapping("/detail")
    public ResponseEntity<ApiResponse<GroupDetailResponse>> detail(@RequestParam String groupKey) {
        return ResponseEntity.ok(ApiResponse.success(groupService.detail(groupKey)));
    }

    /**
     * POST /api/admin/document-groups/changes/preview — 묶음 작업 미리 보기. DB를 바꾸지 않는다.
     *
     * @param request 묶음 작업
     * @return 미리 보기
     */
    @PostMapping("/changes/preview")
    public ResponseEntity<ApiResponse<ChangePreview>> preview(@RequestBody GroupChangeRequest request) {
        return ResponseEntity.ok(ApiResponse.success(changeService.preview(request)));
    }

    /**
     * POST /api/admin/document-groups/changes — 묶음 작업 반영. 색인은 뒤에서 넣고 202를 돌려준다.
     *
     * @param request  묶음 작업
     * @param username 요청한 관리자 아이디
     * @return 반영 번호, 상태, 방법
     */
    @PostMapping("/changes")
    public ResponseEntity<ApiResponse<ChangeStarted>> apply(@RequestBody GroupChangeRequest request,
                                                            @AuthenticationPrincipal String username) {
        Long userId = userRepository.findByUsername(username)
                .orElseThrow(() -> new CustomException(ErrorCode.USER_NOT_FOUND)).getId();
        ChangeResult result = changeService.apply(request, userId);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.success(new ChangeStarted(result.changeId(), result.status(), result.method())));
    }

    /**
     * 시작한 묶음 작업.
     *
     * @param changeId 반영 번호
     * @param status   지금 상태
     * @param method   서버가 고른 방법
     */
    public record ChangeStarted(Long changeId, DocumentChange.Status status, DocumentChange.Method method) {
    }
}

package com.documind.documind.domain.document.check;

import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.global.common.ApiResponse;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import jakarta.validation.Valid;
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

/**
 * 검사 관리자 API(#366, 6-5절 17, 18번). 경로가 /api/admin 아래라 ADMIN만 부른다(SecurityConfig).
 */
@RestController
@RequestMapping("/api/admin/checks")
@RequiredArgsConstructor
public class CheckController {

    private final CheckService checkService;
    private final UserRepository userRepository;

    /**
     * POST /api/admin/checks — 검사를 시작한다. 세기는 뒤에서 하고 202를 돌려준다.
     *
     * @param request  범위와 항목(비우면 여덟 모두)
     * @param username 요청한 관리자 아이디
     * @return 검사 번호와 상태
     */
    @PostMapping
    public ResponseEntity<ApiResponse<CheckService.Started>> start(@Valid @RequestBody CheckRequest request,
                                                                   @AuthenticationPrincipal String username) {
        Long userId = userRepository.findByUsername(username)
                .orElseThrow(() -> new CustomException(ErrorCode.USER_NOT_FOUND)).getId();
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.success(checkService.start(request, userId)));
    }

    /**
     * GET /api/admin/checks/{id} — 검사 결과. RUNNING이면 진행만 있다.
     *
     * @param id 검사 번호
     * @return 결과
     */
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<CheckResponse>> find(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(checkService.find(id)));
    }
}

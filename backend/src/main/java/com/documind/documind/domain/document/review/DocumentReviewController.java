package com.documind.documind.domain.document.review;

import com.documind.documind.global.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 문서 검토 관리자 API(#358). 경로가 /api/admin 아래라 ADMIN만 부른다(SecurityConfig).
 */
@RestController
@RequestMapping("/api/admin/documents/{id}/review")
@RequiredArgsConstructor
public class DocumentReviewController {

    private final ReviewCandidateService candidateService;

    /**
     * POST …/review/candidates — 후보 만들기를 시작한다. 후보는 뒤에서 만들고 202를 돌려준다.
     *
     * @param id      문서 번호
     * @param request 후보를 낼 방법
     * @return 검토 번호와 후보 만들기 상태
     */
    @PostMapping("/candidates")
    public ResponseEntity<ApiResponse<ReviewCandidateService.Started>> candidates(
            @PathVariable Long id, @RequestBody(required = false) CandidatesRequest request) {
        String method = request == null ? null : request.method();
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.success(candidateService.start(id, method)));
    }

    /**
     * 후보 만들기 요청.
     *
     * @param method 후보를 낼 방법(RULE)
     */
    public record CandidatesRequest(String method) {
    }
}

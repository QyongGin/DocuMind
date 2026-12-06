package com.documind.documind.domain.document.review;

import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.change.ChangePreview;
import com.documind.documind.domain.document.change.ChangeResult;
import com.documind.documind.domain.document.change.DocumentChange;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 문서 검토 관리자 API(#358): 후보 만들기, 검토 조회, 초안 저장과 결정, 반영, 지난 판 대장 받기. 경로가 /api/admin 아래라
 * ADMIN만 부른다(SecurityConfig).
 */
@RestController
@RequestMapping("/api/admin/documents/{id}/review")
@RequiredArgsConstructor
public class DocumentReviewController {

    private final ReviewCandidateService candidateService;
    private final DocumentReviewService reviewService;
    private final UserRepository userRepository;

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
     * GET …/review — 검토 화면 전체.
     *
     * @param id 문서 번호
     * @return 검토 화면
     */
    @GetMapping
    public ResponseEntity<ApiResponse<DocumentReviewResponse>> find(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(reviewService.find(id)));
    }

    /**
     * PUT …/review — 초안 저장과 결정.
     *
     * @param id       문서 번호
     * @param request  초안과 결정
     * @param username 요청한 관리자 아이디
     * @return 저장한 뒤의 검토 화면
     */
    @PutMapping
    public ResponseEntity<ApiResponse<DocumentReviewResponse>> save(@PathVariable Long id,
                                                                    @Valid @RequestBody ReviewDraftRequest request,
                                                                    @AuthenticationPrincipal String username) {
        return ResponseEntity.ok(ApiResponse.success(reviewService.save(id, request, userId(username))));
    }

    /**
     * POST /api/admin/documents/{id}/review/preview — 지금 초안을 반영하면 해 탭이 어떻게 되나(7번). DB를 바꾸지 않는다.
     *
     * @param id 문서 번호
     * @return 미리 보기(6-7절 모양)
     */
    @PostMapping("/preview")
    public ResponseEntity<ApiResponse<ChangePreview>> preview(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(reviewService.preview(id)));
    }

    /**
     * POST …/review/apply — 승인한 검토를 반영한다. 색인은 뒤에서 넣고 202를 돌려준다.
     *
     * @param id       문서 번호
     * @param username 요청한 관리자 아이디
     * @return 반영 번호, 상태, 방법, 문서마다 방법
     */
    @PostMapping("/apply")
    public ResponseEntity<ApiResponse<ApplyResponse>> apply(@PathVariable Long id,
                                                            @AuthenticationPrincipal String username) {
        ChangeResult result = reviewService.apply(id, userId(username));
        List<ApplyResponse.DocumentMethod> documents = result.documentMethods().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> new ApplyResponse.DocumentMethod(entry.getKey(), entry.getValue())).toList();
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.success(
                new ApplyResponse(result.changeId(), result.status(), result.method(), documents)));
    }

    /**
     * GET …/review/inherit?fromDocumentId= — 지난 판 대장을 이 문서의 표에 맞춘 줄 번호. 저장하지 않는다.
     *
     * @param id             문서 번호
     * @param fromDocumentId 지난 판 문서
     * @return 표마다 고를 줄 번호
     */
    @GetMapping("/inherit")
    public ResponseEntity<ApiResponse<DocumentReviewService.InheritResponse>> inherit(
            @PathVariable Long id, @RequestParam Long fromDocumentId) {
        return ResponseEntity.ok(ApiResponse.success(reviewService.inherit(id, fromDocumentId)));
    }

    private Long userId(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new CustomException(ErrorCode.USER_NOT_FOUND)).getId();
    }

    /**
     * 후보 만들기 요청.
     *
     * @param method 후보를 낼 방법(RULE)
     */
    public record CandidatesRequest(String method) {
    }

    /**
     * 반영 시작 응답.
     *
     * @param changeId  반영 번호
     * @param status    지금 상태
     * @param method    반영 전체의 방법
     * @param documents 문서마다 방법(문서 번호 차례)
     */
    public record ApplyResponse(Long changeId, DocumentChange.Status status, DocumentChange.Method method,
                                List<DocumentMethod> documents) {

        /**
         * 문서 하나의 방법.
         *
         * @param documentId 문서 번호
         * @param method     방법
         */
        public record DocumentMethod(Long documentId, DocumentChange.Method method) {
        }
    }
}

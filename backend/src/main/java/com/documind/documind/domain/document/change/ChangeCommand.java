package com.documind.documind.domain.document.change;

import java.util.List;
import java.util.Objects;

/**
 * 반영 요청 하나(#350). 검토 반영, 묶음 작업, 되돌리기가 같은 엔진({@link DocumentChangeService#apply})을 쓴다.
 *
 * @param kind            반영 종류
 * @param requestJson     받은 요청 본문(기록용 JSON 글)
 * @param createdBy       요청한 관리자(users.id)
 * @param targets         문서마다 가질 값(같은 문서는 한 번만)
 * @param reviewId        이 반영이 끝나면 닫을 검토. 없으면 null
 * @param revertsChangeId 되돌리기면 되돌릴 반영. 아니면 null
 * @param previewJson     반영 때 센 미리 보기 JSON 글. 없으면 null
 */
public record ChangeCommand(DocumentChange.Kind kind, String requestJson, Long createdBy, List<ChangeTarget> targets,
                            Long reviewId, Long revertsChangeId, String previewJson) {

    /**
     * 빈 값을 막고 목록을 복사한다.
     */
    public ChangeCommand {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(createdBy, "createdBy");
        requestJson = requestJson == null ? "{}" : requestJson;
        targets = List.copyOf(targets);
        if (targets.stream().map(ChangeTarget::documentId).distinct().count() != targets.size()) {
            throw new IllegalArgumentException("같은 문서의 목표가 둘 이상입니다.");
        }
    }

    /**
     * 검토와 되돌리기와 미리 보기 없이 만든다.
     *
     * @param kind        반영 종류
     * @param requestJson 받은 요청 본문
     * @param createdBy   요청한 관리자
     * @param targets     문서마다 가질 값
     * @return 반영 요청
     */
    public static ChangeCommand of(DocumentChange.Kind kind, String requestJson, Long createdBy,
                                   List<ChangeTarget> targets) {
        return new ChangeCommand(kind, requestJson, createdBy, targets, null, null, null);
    }

    /**
     * 반영이 끝나면 닫을 검토를 붙인다.
     *
     * @param reviewId 검토
     * @return 새 요청
     */
    public ChangeCommand withReview(Long reviewId) {
        return new ChangeCommand(kind, requestJson, createdBy, targets, reviewId, revertsChangeId, previewJson);
    }

    /**
     * 되돌릴 반영을 붙인다(종류는 REVERT여야 한다).
     *
     * @param changeId 되돌릴 반영
     * @return 새 요청
     */
    public ChangeCommand reverting(Long changeId) {
        return new ChangeCommand(kind, requestJson, createdBy, targets, reviewId, changeId, previewJson);
    }

    /**
     * 반영 때 센 미리 보기를 붙인다.
     *
     * @param json 미리 보기 JSON 글
     * @return 새 요청
     */
    public ChangeCommand withPreview(String json) {
        return new ChangeCommand(kind, requestJson, createdBy, targets, reviewId, revertsChangeId, json);
    }
}

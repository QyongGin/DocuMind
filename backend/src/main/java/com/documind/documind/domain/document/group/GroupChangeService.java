package com.documind.documind.domain.document.group;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.change.ChangeCommand;
import com.documind.documind.domain.document.change.ChangePreview;
import com.documind.documind.domain.document.change.ChangePreviewService;
import com.documind.documind.domain.document.change.ChangeResult;
import com.documind.documind.domain.document.change.ChangeTarget;
import com.documind.documind.domain.document.change.DocumentChange;
import com.documind.documind.domain.document.change.DocumentChangeService;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 묶음 작업 다섯의 미리 보기와 반영(#366, 6-3절 12, 13번). 요청을 문서마다 목표 값({@link ChangeTarget})으로 바꿔
 * 미리 보기({@link ChangePreviewService})와 반영 엔진({@link DocumentChangeService})에 넘긴다. 방법은 엔진이 고른다
 * (대표 고르기는 DB만, 나머지는 메타데이터만).
 *
 * <p>공통 검사(400 GROUP_CHANGE_INVALID, {@code detail.field}): 문서가 살아 있고 검토 대기나 승인 안 함이 아님(그 문서는
 * 검토 화면에서 다룬다), 묶음 이름은 앞뒤 공백을 빼고 1~200자, 학년도는 1990~2100. 바뀌는 칸이 없는 요청도 400이다.</p>
 */
@Service
@RequiredArgsConstructor
public class GroupChangeService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_DOCUMENTS = 200;
    private static final int MAX_GROUP_KEY_LENGTH = 200;
    private static final int MIN_YEAR = 1990;
    private static final int MAX_YEAR = 2100;
    private static final Set<String> TYPES = Set.of("MOVE", "MERGE", "SPLIT", "PRIMARY", "YEAR");

    private final DocumentGroupRepository groupRepository;
    private final ChangePreviewService previewService;
    private final DocumentChangeService changeService;

    /**
     * 묶음 작업을 반영하면 해 탭이 어떻게 바뀌는지 센다. DB는 바꾸지 않는다.
     *
     * @param request 묶음 작업
     * @return 미리 보기(6-7절 모양)
     * @throws CustomException 값이 틀리면 GROUP_CHANGE_INVALID, 합칠 묶음이 없으면 GROUP_NOT_FOUND
     */
    public ChangePreview preview(GroupChangeRequest request) {
        return previewService.preview(targets(request));
    }

    /**
     * 묶음 작업을 반영한다. 반영 때 센 미리 보기를 기록에 남긴다.
     *
     * @param request 묶음 작업
     * @param userId  요청한 관리자(users.id)
     * @return 반영 번호, 상태, 방법(대표 고르기는 바로 APPLIED)
     * @throws CustomException {@link #preview}의 오류, 반영 중이면 CHANGE_IN_PROGRESS
     */
    public ChangeResult apply(GroupChangeRequest request, Long userId) {
        List<ChangeTarget> targets = targets(request);
        ChangePreview preview = previewService.preview(targets);
        DocumentChange.Kind kind = DocumentChange.Kind.valueOf(request.type());
        return changeService.apply(ChangeCommand.of(kind, write(request), userId, targets)
                .withPreview(preview.toJson()));
    }

    /**
     * 묶음 작업을 문서마다 목표 값으로 바꾼다.
     *
     * @param request 묶음 작업
     * @return 바뀌는 문서의 목표 값(비어 있지 않음)
     * @throws CustomException 값이 틀리면 GROUP_CHANGE_INVALID, 합칠 묶음이 없으면 GROUP_NOT_FOUND
     */
    List<ChangeTarget> targets(GroupChangeRequest request) {
        String type = request.type() == null ? "" : request.type();
        if (!TYPES.contains(type)) {
            throw invalid("type", "작업 종류는 MOVE, MERGE, SPLIT, PRIMARY, YEAR 가운데 하나예요.");
        }
        List<ChangeTarget> targets = switch (type) {
            case "MOVE" -> move(request);
            case "MERGE" -> merge(request);
            case "SPLIT" -> split(request);
            case "PRIMARY" -> primary(request);
            default -> year(request);
        };
        if (targets.isEmpty()) {
            throw invalid("type", "바뀌는 문서가 없어요.");
        }
        return targets;
    }

    // ---- 다섯 작업

    private List<ChangeTarget> move(GroupChangeRequest request) {
        String to = groupKey(request.toGroupKey(), "toGroupKey", false);
        return usable(request.documentIds(), "documentIds").stream()
                .filter(document -> !Objects.equals(document.getGroupKey(), to))
                .map(document -> ChangeTarget.of(document.getId()).groupKey(to)).toList();
    }

    private List<ChangeTarget> merge(GroupChangeRequest request) {
        String to = groupKey(request.toGroupKey(), "toGroupKey", true);
        if (request.fromGroupKeys() == null || request.fromGroupKeys().isEmpty()) {
            throw invalid("fromGroupKeys", "합칠 묶음을 하나 이상 골라 주세요.");
        }
        List<String> from = request.fromGroupKeys().stream().map(key -> groupKey(key, "fromGroupKeys", true))
                .distinct().toList();
        List<Document> documents = groupRepository.findGroups(from);
        if (documents.isEmpty()) {
            throw new CustomException(ErrorCode.GROUP_NOT_FOUND);
        }
        return documents.stream().filter(document -> !to.equals(document.getGroupKey()))
                .map(document -> ChangeTarget.of(document.getId()).groupKey(to)).toList();
    }

    private List<ChangeTarget> split(GroupChangeRequest request) {
        String from = groupKey(request.groupKey(), "groupKey", true);
        String to = groupKey(request.newGroupKey(), "newGroupKey", true);
        if (!groupRepository.findGroup(to).isEmpty()) {
            throw invalid("newGroupKey", "이미 있는 묶음 이름이에요. 합치기를 쓰세요.");
        }
        List<Document> documents = usable(request.documentIds(), "documentIds");
        for (Document document : documents) {
            if (!from.equals(document.getGroupKey())) {
                throw invalid("documentIds", "이 묶음에 없는 문서예요. 문서 " + document.getId(), document.getId());
            }
        }
        return documents.stream().map(document -> ChangeTarget.of(document.getId()).groupKey(to)).toList();
    }

    // 고른 문서를 대표로 켜고, 같은 묶음 같은 해의 다른 대표는 같은 명령에서 끈다
    private List<ChangeTarget> primary(GroupChangeRequest request) {
        String groupKey = groupKey(request.groupKey(), "groupKey", true);
        Integer year = year(request.academicYear(), true);
        List<Document> slot = groupRepository.findGroup(groupKey).stream()
                .filter(document -> year.equals(document.getAcademicYear())).toList();
        Long chosen = request.documentId();
        if (chosen != null && slot.stream().noneMatch(document -> document.getId().equals(chosen))) {
            throw invalid("documentId", "그 묶음, 그 해의 문서가 아니에요. 문서 " + chosen, chosen);
        }
        if (chosen != null) {
            usable(List.of(chosen), "documentId");
        }
        List<ChangeTarget> targets = new ArrayList<>();
        for (Document document : slot) {
            boolean primary = document.getId().equals(chosen);
            if (primary != document.isYearPrimary()) {
                targets.add(ChangeTarget.of(document.getId()).yearPrimary(primary));
            }
        }
        return targets;
    }

    private List<ChangeTarget> year(GroupChangeRequest request) {
        if (request.documentId() == null) {
            throw invalid("documentId", "학년도를 고칠 문서를 골라 주세요.");
        }
        Integer year = year(request.academicYear(), false);
        Document document = usable(List.of(request.documentId()), "documentId").get(0);
        return Objects.equals(document.getAcademicYear(), year) ? List.of()
                : List.of(ChangeTarget.of(document.getId()).academicYear(year));
    }

    // ---- 검사

    // 살아 있고 검토 대기나 승인 안 함이 아닌 문서(요청 차례, 겹친 번호는 하나로)
    private List<Document> usable(List<Long> ids, String field) {
        if (ids == null || ids.isEmpty() || ids.size() > MAX_DOCUMENTS || ids.stream().anyMatch(Objects::isNull)) {
            throw invalid(field, "문서를 1~" + MAX_DOCUMENTS + "개 골라 주세요.");
        }
        List<Long> distinct = ids.stream().distinct().toList();
        Map<Long, Document> found = new LinkedHashMap<>();
        groupRepository.findActive(distinct).forEach(document -> found.put(document.getId(), document));
        List<Document> documents = new ArrayList<>();
        for (Long id : distinct) {
            Document document = found.get(id);
            if (document == null) {
                throw invalid(field, "없는 문서예요. 문서 " + id, id);
            }
            if (document.getReviewStatus() == DocumentReviewStatus.PENDING
                    || document.getReviewStatus() == DocumentReviewStatus.REJECTED) {
                throw invalid(field, "검토 대기나 승인 안 함 문서는 검토 화면에서 다뤄요. 문서 " + id, id);
            }
            documents.add(document);
        }
        return documents;
    }

    // 묶음 이름: 앞뒤 공백을 빼고 1~200자. required가 아니면 비운 이름(null)을 허용한다
    private static String groupKey(String value, String field, boolean required) {
        String key = value == null ? null : value.trim();
        if (key == null || key.isEmpty()) {
            if (required) {
                throw invalid(field, "묶음 이름을 넣어 주세요.");
            }
            return null;
        }
        if (key.length() > MAX_GROUP_KEY_LENGTH) {
            throw invalid(field, "묶음 이름은 " + MAX_GROUP_KEY_LENGTH + "자까지예요.");
        }
        return key;
    }

    private static Integer year(Integer value, boolean required) {
        if (value == null) {
            if (required) {
                throw invalid("academicYear", "학년도를 넣어 주세요.");
            }
            return null;
        }
        if (value < MIN_YEAR || value > MAX_YEAR) {
            throw invalid("academicYear", "학년도는 " + MIN_YEAR + "~" + MAX_YEAR + "이어야 해요.");
        }
        return value;
    }

    private static CustomException invalid(String field, String message) {
        return new CustomException(ErrorCode.GROUP_CHANGE_INVALID, message, Map.of("field", field));
    }

    private static CustomException invalid(String field, String message, Long documentId) {
        return new CustomException(ErrorCode.GROUP_CHANGE_INVALID, message,
                Map.of("field", field, "documentId", documentId));
    }

    private static String write(GroupChangeRequest request) {
        try {
            return JSON.writeValueAsString(request);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("묶음 작업 요청을 JSON으로 만들지 못했습니다.", e);
        }
    }
}

package com.documind.documind.domain.document.group;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.EditionFinder;
import com.documind.documind.domain.document.EditionFinder.Candidate;
import com.documind.documind.domain.document.change.DocumentChange;
import com.documind.documind.domain.document.change.DocumentLatestChangeRepository;
import com.documind.documind.domain.document.review.DocumentReview;
import com.documind.documind.domain.document.review.ReviewDraft;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse.Summary;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 묶음 목록과 묶음 하나(#366, 6-3절 10, 11번). 묶음은 따로 표가 없고 {@code documents.group_key}가 같은 살아 있는 문서다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentGroupService {

    private final DocumentGroupRepository groupRepository;
    private final DocumentLatestChangeRepository latestChangeRepository;
    private final FastApiClient fastApiClient;

    /**
     * 묶음 목록. 문서 수 많은 순, 같으면 묶음 이름 순.
     *
     * @param query 묶음 이름 부분 일치(대소문자 무시). 비었으면 모두
     * @param page  쪽 번호(0부터)
     * @param size  쪽 크기
     * @return 거른 묶음 수와 한 쪽
     */
    @Transactional(readOnly = true)
    public GroupListResponse list(String query, int page, int size) {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        Map<String, List<Document>> groups = groupRepository.findAllGrouped().stream()
                .filter(document -> document.getGroupKey().toLowerCase(Locale.ROOT).contains(needle))
                .collect(Collectors.groupingBy(Document::getGroupKey, LinkedHashMap::new, Collectors.toList()));
        Map<String, Long> pending = groupRepository.findPendingDrafts(DocumentReviewStatus.PENDING,
                        DocumentReview.State.OPEN).stream()
                .map(json -> ReviewDraft.read(json).groupKey())
                .filter(Objects::nonNull)
                .collect(Collectors.groupingBy(key -> key, Collectors.counting()));

        List<GroupListResponse.Group> all = groups.entrySet().stream()
                .map(entry -> summary(entry.getKey(), entry.getValue(),
                        pending.getOrDefault(entry.getKey(), 0L).intValue()))
                .sorted(Comparator.comparingInt(GroupListResponse.Group::documentCount).reversed()
                        .thenComparing(GroupListResponse.Group::groupKey))
                .toList();
        int from = Math.min(page * size, all.size());
        return new GroupListResponse(all.size(), all.subList(from, Math.min(from + size, all.size())));
    }

    /**
     * 묶음 하나: 문서(학년도 큰 순, 학년도 없는 문서는 끝), 해마다 문서와 대표, 해 탭 수와 탭이 안 뜨는 까닭.
     * 해 탭은 답 화면과 같은 {@link EditionFinder}로 그 자리에서 센다(문서마다 AI 서버 표 목록 한 번).
     *
     * @param groupKey 묶음 값
     * @return 묶음 하나
     * @throws CustomException 살아 있는 문서가 없으면 GROUP_NOT_FOUND
     */
    public GroupDetailResponse detail(String groupKey) {
        String key = groupKey == null ? "" : groupKey.trim();
        List<Document> documents = key.isEmpty() ? List.of() : groupRepository.findGroup(key);
        if (documents.isEmpty()) {
            throw new CustomException(ErrorCode.GROUP_NOT_FOUND);
        }
        List<Document> ordered = documents.stream()
                .sorted(Comparator.comparing(Document::getAcademicYear, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(Document::getId))
                .toList();
        Map<Long, List<Summary>> tables = new HashMap<>();
        List<Candidate> candidates = ordered.stream().map(Candidate::of).toList();
        int withTabs = 0;
        int withoutTabs = 0;
        Map<String, Integer> reasons = new TreeMap<>();
        for (Candidate candidate : candidates) {
            for (Summary table : tables(candidate.documentId(), tables)) {
                EditionFinder.Result result = EditionFinder.find(candidate, table.tableNumber(), candidates,
                        id -> tables(id, tables));
                if (result.hasTabs()) {
                    withTabs++;
                } else {
                    withoutTabs++;
                    reasons.merge(result.reason().name(), 1, Integer::sum);
                }
            }
        }
        Map<Long, DocumentChange.Status> lastStatus = new HashMap<>();
        latestChangeRepository.findLatestStatuses(ordered.stream().map(Document::getId).toList())
                .forEach(row -> lastStatus.put(row.getDocumentId(), row.getStatus()));

        List<GroupDetailResponse.Member> members = ordered.stream().map(document -> new GroupDetailResponse.Member(
                document.getId(), document.getOriginalName(), document.getAcademicYear(), document.isYearPrimary(),
                document.getReviewStatus(), document.isSearchExcluded(), postedAt(document),
                tables.getOrDefault(document.getId(), List.of()).size(), lastStatus.get(document.getId()))).toList();
        return new GroupDetailResponse(key, members, years(ordered),
                new GroupDetailResponse.Tabs(withTabs, withoutTabs, reasons));
    }

    // 묶음 목록 한 줄. 같은 해 여럿은 해 탭에 드는 문서(검토 대기, 승인 안 함 제외)로 센다
    private static GroupListResponse.Group summary(String groupKey, List<Document> documents, int pendingCount) {
        List<Integer> years = documents.stream().map(Document::getAcademicYear).filter(Objects::nonNull).distinct()
                .sorted().toList();
        List<GroupListResponse.MultiDocYear> multi = new ArrayList<>();
        documents.stream().filter(document -> document.getAcademicYear() != null)
                .filter(document -> Candidate.of(document).inTabs())
                .collect(Collectors.groupingBy(Document::getAcademicYear, TreeMap::new, Collectors.toList()))
                .forEach((year, inYear) -> {
                    if (inYear.size() > 1) {
                        multi.add(new GroupListResponse.MultiDocYear(year, inYear.size(), primaryOf(inYear)));
                    }
                });
        int missing = (int) documents.stream().filter(document -> document.getAcademicYear() == null).count();
        return new GroupListResponse.Group(groupKey, documents.size(), years, multi, missing, pendingCount);
    }

    // 해마다 문서(학년도 큰 순). 학년도 없는 문서는 넣지 않는다
    private static List<GroupDetailResponse.Year> years(List<Document> ordered) {
        Map<Integer, List<Document>> byYear = new LinkedHashMap<>();
        ordered.stream().filter(document -> document.getAcademicYear() != null)
                .forEach(document -> byYear.computeIfAbsent(document.getAcademicYear(), y -> new ArrayList<>())
                        .add(document));
        return byYear.entrySet().stream().map(entry -> new GroupDetailResponse.Year(entry.getKey(),
                entry.getValue().stream().map(Document::getId).toList(), primaryOf(entry.getValue()),
                entry.getValue().size() > 1)).toList();
    }

    private static Long primaryOf(List<Document> documents) {
        return documents.stream().filter(Document::isYearPrimary).map(Document::getId).findFirst().orElse(null);
    }

    // 게시일. 대장에 없으면 올린 날
    private static LocalDate postedAt(Document document) {
        if (document.getSourcePostedAt() != null) {
            return document.getSourcePostedAt();
        }
        return document.getCreatedAt() == null ? null : document.getCreatedAt().toLocalDate();
    }

    // 문서 하나의 표 목록. 한 번만 읽고, 읽지 못하면 표가 없는 것으로 센다(답 화면의 해 탭과 같다)
    private List<Summary> tables(Long documentId, Map<Long, List<Summary>> cache) {
        return cache.computeIfAbsent(documentId, id -> {
            try {
                FastApiDocumentTablesResponse response = fastApiClient.getDocumentTables(id);
                return response == null || response.tables() == null ? List.of() : response.tables();
            } catch (RuntimeException e) {
                log.warn("묶음 표 목록을 읽지 못했습니다. documentId={}", id, e);
                return List.of();
            }
        });
    }
}

package com.documind.documind.domain.document.change;

import com.documind.documind.domain.chat.TableEdition;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.EditionFinder;
import com.documind.documind.domain.document.EditionFinder.Candidate;
import com.documind.documind.domain.document.change.DocumentChangeItem.Field;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse.Summary;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 반영 미리 보기 계산(#351, 6-7절). DB를 바꾸지 않고, 목표 값으로 만든 「반영 뒤 값」을 {@link EditionFinder}에 넣어 해 탭을
 * 센다. 답 화면의 해 탭과 같은 규칙이다.
 *
 * <p>센 범위: 대상 문서의 앞 묶음과 뒤 묶음 모두의 살아 있는 문서, 그 문서의 모든 표. 표 목록은 AI 서버에서 문서마다 한 번
 * 읽고, 읽지 못한 문서는 표가 없는 것으로 센다.</p>
 */
@Slf4j
@Service
public class ChangePreviewService {

    private final ChangePreviewDocumentRepository documentRepository;
    private final FastApiClient fastApiClient;

    /**
     * @param documentRepository 미리 보기용 문서 읽기
     * @param fastApiClient      문서 표 목록
     */
    public ChangePreviewService(ChangePreviewDocumentRepository documentRepository, FastApiClient fastApiClient) {
        this.documentRepository = documentRepository;
        this.fastApiClient = fastApiClient;
    }

    /**
     * 목표 값으로 반영하면 해 탭이 어떻게 바뀌는지 센다.
     *
     * @param targets 문서마다 가질 값({@link DocumentChangeService#apply}에 넘길 것과 같다)
     * @return 미리 보기
     * @throws CustomException 없는 문서가 있으면 DOCUMENT_NOT_FOUND
     */
    public ChangePreview preview(List<ChangeTarget> targets) {
        Map<Long, Candidate> before = new HashMap<>();
        Map<Long, Candidate> after = new HashMap<>();
        if (targets.isEmpty()) {
            return count(before, after, Set.of(), new HashMap<>());
        }
        List<Document> changed = documentRepository.findActive(targets.stream().map(ChangeTarget::documentId).toList());
        if (changed.size() != targets.stream().map(ChangeTarget::documentId).distinct().count()) {
            throw new CustomException(ErrorCode.DOCUMENT_NOT_FOUND);
        }
        Map<Long, Document> byId = new HashMap<>();
        changed.forEach(document -> byId.put(document.getId(), document));

        Set<String> groups = new TreeSet<>();
        for (ChangeTarget target : targets) {
            Candidate now = Candidate.of(byId.get(target.documentId()));
            Candidate next = afterValues(now, target);
            before.put(now.documentId(), now);
            after.put(next.documentId(), next);
            addGroup(groups, now.groupKey());
            addGroup(groups, next.groupKey());
        }
        if (!groups.isEmpty()) {
            for (Document document : documentRepository.findActiveInGroups(groups)) {
                Candidate now = Candidate.of(document);
                before.putIfAbsent(now.documentId(), now);
                after.putIfAbsent(now.documentId(), now);
            }
        }
        return count(before, after, groups, new HashMap<>());
    }

    // 쓰는 순서는 반영 엔진(DocumentChangeWriter)과 같다: 검토 상태 → 묶음 → 학년도 → 대표
    private static Candidate afterValues(Candidate now, ChangeTarget target) {
        Map<Field, String> values = target.values();
        String groupKey = now.groupKey();
        Integer year = now.academicYear();
        boolean primary = now.yearPrimary();
        DocumentReviewStatus review = now.reviewStatus();
        if (target.has(Field.REVIEW_STATUS)) {
            String value = values.get(Field.REVIEW_STATUS);
            DocumentReviewStatus next = value == null ? null : DocumentReviewStatus.valueOf(value);
            // 검토 대기와 승인 안 함은 묶음을 비우고 대표를 끈다(Document.markPendingReview)
            if ((next == DocumentReviewStatus.PENDING || next == DocumentReviewStatus.REJECTED) && next != review) {
                groupKey = null;
                primary = false;
            }
            review = next;
        }
        if (target.has(Field.GROUP_KEY)) {
            groupKey = values.get(Field.GROUP_KEY);
        }
        if (target.has(Field.ACADEMIC_YEAR)) {
            String value = values.get(Field.ACADEMIC_YEAR);
            year = value == null ? null : Integer.valueOf(value);
        }
        if (target.has(Field.YEAR_PRIMARY)) {
            primary = Boolean.parseBoolean(values.get(Field.YEAR_PRIMARY));
        }
        return new Candidate(now.documentId(), groupKey, year, primary, review);
    }

    private ChangePreview count(Map<Long, Candidate> before, Map<Long, Candidate> after, Set<String> groups,
                                Map<Long, List<Summary>> tableCache) {
        List<Candidate> beforeAll = List.copyOf(before.values());
        List<Candidate> afterAll = List.copyOf(after.values());
        int tablesBefore = 0;
        int tablesAfter = 0;
        int unchanged = 0;
        List<ChangePreview.Table> gained = new ArrayList<>();
        List<ChangePreview.Table> lost = new ArrayList<>();
        // 묶음 → 해 → 그 해가 빠져 탭을 잃은 표 수
        Map<String, Map<Integer, Integer>> multiMatch = new TreeMap<>();

        for (Long documentId : new TreeSet<>(after.keySet())) {
            for (Summary table : tables(documentId, tableCache)) {
                EditionFinder.Result was = EditionFinder.find(before.get(documentId), table.tableNumber(), beforeAll,
                        id -> tables(id, tableCache));
                EditionFinder.Result will = EditionFinder.find(after.get(documentId), table.tableNumber(), afterAll,
                        id -> tables(id, tableCache));
                tablesBefore += was.hasTabs() ? 1 : 0;
                tablesAfter += will.hasTabs() ? 1 : 0;
                if (was.hasTabs() && will.hasTabs()) {
                    unchanged++;
                } else if (will.hasTabs()) {
                    gained.add(new ChangePreview.Table(documentId, table.tableNumber(), table.title(),
                            years(will), null));
                } else if (was.hasTabs()) {
                    lost.add(new ChangePreview.Table(documentId, table.tableNumber(), table.title(), years(was),
                            will.reason()));
                }
                String groupKey = after.get(documentId).groupKey();
                for (Integer year : will.multiMatchYears()) {
                    multiMatch.computeIfAbsent(groupKey, key -> new TreeMap<>()).merge(year, 1, Integer::sum);
                }
            }
        }

        List<ChangePreview.Group> groupCounts = new ArrayList<>();
        List<ChangePreview.Warning> warnings = new ArrayList<>();
        multiMatch.forEach((groupKey, years) -> years.forEach((year, tables) -> warnings.add(new ChangePreview.Warning(
                ChangePreview.WarningCode.MULTI_MATCH_IN_YEAR, groupKey, year, null,
                year + "학년도에 문서가 둘 이상이라 표 " + tables + "개가 탭에서 빠져요. 대표 문서를 고르세요."))));
        for (String groupKey : groups) {
            int documentsBefore = (int) beforeAll.stream().filter(c -> groupKey.equals(c.groupKey())).count();
            int documentsAfter = (int) afterAll.stream().filter(c -> groupKey.equals(c.groupKey())).count();
            groupCounts.add(new ChangePreview.Group(groupKey, documentsBefore, documentsAfter));
            afterAll.stream().filter(c -> groupKey.equals(c.groupKey()))
                    .filter(c -> c.academicYear() == null && c.inTabs())
                    .sorted((a, b) -> Long.compare(a.documentId(), b.documentId()))
                    .forEach(c -> warnings.add(new ChangePreview.Warning(ChangePreview.WarningCode.YEAR_MISSING,
                            groupKey, null, c.documentId(),
                            "문서 " + c.documentId() + "에 학년도가 없어 해 탭에 들지 않아요.")));
            // 둘 이상이던 묶음이 하나로 줄 때만. 새 묶음(0→1)과 원래 하나이던 묶음은 해 탭이 생기거나 사라지지 않는다
            if (documentsBefore >= 2 && documentsAfter == 1) {
                warnings.add(new ChangePreview.Warning(ChangePreview.WarningCode.GROUP_EMPTIED, groupKey, null, null,
                        "이 묶음에 문서가 하나만 남아 해 탭이 뜨지 않아요."));
            }
        }
        return new ChangePreview(tablesBefore, tablesAfter, gained, lost, unchanged, groupCounts, warnings);
    }

    private static List<Integer> years(EditionFinder.Result result) {
        return result.editions().stream().map(TableEdition::academicYear).toList();
    }

    private static void addGroup(Set<String> groups, String groupKey) {
        if (groupKey != null) {
            groups.add(groupKey);
        }
    }

    // 문서 하나의 표 목록. 문서마다 한 번 읽고, 읽지 못하면 표가 없는 것으로 센다(답 화면의 해 탭과 같다)
    private List<Summary> tables(Long documentId, Map<Long, List<Summary>> cache) {
        return cache.computeIfAbsent(documentId, id -> {
            try {
                FastApiDocumentTablesResponse response = fastApiClient.getDocumentTables(id);
                return response == null || response.tables() == null ? List.of() : response.tables();
            } catch (RuntimeException e) {
                log.warn("미리 보기 표 목록을 읽지 못했습니다. documentId={}", id, e);
                return List.of();
            }
        });
    }
}

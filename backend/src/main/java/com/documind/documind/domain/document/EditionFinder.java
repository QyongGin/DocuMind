package com.documind.documind.domain.document;

import com.documind.documind.domain.chat.TableEdition;
import com.documind.documind.domain.chat.TableMatcher;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse.Summary;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * 표 하나의 해 탭(같은 묶음의 다른 학년도 문서에 있는 같은 표)을 찾는 순수 함수(#351). 답 화면의 해 탭, 반영 미리 보기, 검사가
 * 같은 규칙을 쓴다. DB와 AI 서버를 직접 읽지 않고 문서 값과 표 목록 함수를 받는다.
 *
 * <p>규칙: 대상 문서에 묶음과 학년도가 있고 검토 대기나 승인 안 함이 아니어야 한다. 같은 묶음에서 학년도가 다른 문서(검토 대기,
 * 승인 안 함 제외)마다 {@link TableMatcher}로 짝 표를 찾는다. 한 해에 문서가 둘 이상이고 그 가운데 대표 문서가 하나 있으면 그
 * 문서만 그 해의 판으로 본다. 한 해에 짝 표가 둘 이상이면 어느 것인지 정하지 못하므로 그 해를 뺀다. 남은 판이 둘 이상이면
 * 탭이 뜬다.</p>
 */
public final class EditionFinder {

    /** 탭이 뜨지 않는 까닭. */
    public enum Reason {
        /** 대상 문서에 묶음 값이 없다. */
        NO_GROUP,
        /** 대상 문서에 학년도가 없다. */
        YEAR_MISSING,
        /** 대상 문서가 검토 대기이거나 승인 안 함이다. */
        REVIEW_PENDING,
        /** 같은 묶음에 학년도가 다른 문서가 없다. */
        NO_OTHER_YEAR,
        /** 다른 해 문서에 짝 표가 없다. */
        NO_MATCH,
        /** 한 해에 짝 표가 둘 이상이라 그 해를 뺐고, 남은 판이 하나다. */
        MULTI_MATCH_IN_YEAR
    }

    private EditionFinder() {
    }

    /**
     * 표 하나의 해 탭을 찾는다.
     *
     * @param target      표가 든 문서
     * @param tableNumber 표 번호(대상 문서 안)
     * @param group       같은 묶음의 문서(대상 문서가 들어 있어도 된다. 다른 묶음 문서는 무시한다)
     * @param tables      문서 번호로 표 목록을 주는 함수. 읽지 못하면 빈 목록을 준다
     * @return 판 목록(최근 해 먼저)과 탭이 뜨지 않는 까닭
     */
    public static Result find(Candidate target, int tableNumber, List<Candidate> group,
                              Function<Long, List<Summary>> tables) {
        if (target.groupKey() == null) {
            return Result.none(Reason.NO_GROUP, Set.of());
        }
        if (target.academicYear() == null) {
            return Result.none(Reason.YEAR_MISSING, Set.of());
        }
        if (!target.inTabs()) {
            return Result.none(Reason.REVIEW_PENDING, Set.of());
        }
        Map<Integer, List<Candidate>> byYear = new LinkedHashMap<>();
        group.stream().filter(other -> target.groupKey().equals(other.groupKey()))
                .filter(other -> other.academicYear() != null && !other.academicYear().equals(target.academicYear()))
                .filter(Candidate::inTabs)
                .filter(other -> !other.documentId().equals(target.documentId()))
                .forEach(other -> byYear.computeIfAbsent(other.academicYear(), year -> new ArrayList<>()).add(other));
        if (byYear.isEmpty()) {
            return Result.none(Reason.NO_OTHER_YEAR, Set.of());
        }
        List<Summary> mine = tables.apply(target.documentId());
        List<TableEdition> editions = new ArrayList<>();
        editions.add(new TableEdition(target.academicYear(), target.documentId(), tableNumber));
        Set<Integer> multiMatchYears = new TreeSet<>();
        byYear.forEach((year, documents) -> {
            List<TableEdition> found = new ArrayList<>();
            for (Candidate other : primaryOrAll(documents)) {
                Optional<Integer> number = TableMatcher.match(mine, tableNumber, tables.apply(other.documentId()));
                number.ifPresent(matched -> found.add(new TableEdition(year, other.documentId(), matched)));
            }
            if (found.size() == 1) {
                editions.add(found.get(0));
            } else if (found.size() > 1) {
                multiMatchYears.add(year);
            }
        });
        if (editions.size() < 2) {
            return Result.none(multiMatchYears.isEmpty() ? Reason.NO_MATCH : Reason.MULTI_MATCH_IN_YEAR,
                    multiMatchYears);
        }
        editions.sort(Comparator.comparingInt(TableEdition::academicYear).reversed());
        return new Result(List.copyOf(editions), null, Set.copyOf(multiMatchYears));
    }

    // 한 해에 문서가 여럿이고 대표 문서가 하나 있으면 그 문서만 본다
    private static List<Candidate> primaryOrAll(List<Candidate> documents) {
        if (documents.size() < 2) {
            return documents;
        }
        List<Candidate> primaries = documents.stream().filter(Candidate::yearPrimary).toList();
        return primaries.size() == 1 ? primaries : documents;
    }

    /**
     * 판을 찾을 때 보는 문서 값. 반영 미리 보기는 DB를 바꾸지 않고 「반영 뒤 값」으로 만들어 넣는다.
     *
     * @param documentId   문서 번호
     * @param groupKey     묶음 값
     * @param academicYear 학년도
     * @param yearPrimary  그 해의 대표 문서인지
     * @param reviewStatus 검토 상태. 검토를 거치지 않았으면 null
     */
    public record Candidate(Long documentId, String groupKey, Integer academicYear, boolean yearPrimary,
                            DocumentReviewStatus reviewStatus) {

        /**
         * 문서 엔티티의 지금 값으로 만든다.
         *
         * @param document 문서
         * @return 판 찾기 값
         */
        public static Candidate of(Document document) {
            return new Candidate(document.getId(), document.getGroupKey(), document.getAcademicYear(),
                    document.isYearPrimary(), document.getReviewStatus());
        }

        /**
         * 해 탭에 들 수 있는 문서인지. 검토 대기와 승인 안 함은 들지 않는다.
         *
         * @return 들 수 있으면 참
         */
        public boolean inTabs() {
            return reviewStatus != DocumentReviewStatus.PENDING && reviewStatus != DocumentReviewStatus.REJECTED;
        }
    }

    /**
     * 판 찾기 결과.
     *
     * @param editions        판 목록(최근 해 먼저). 탭이 뜨지 않으면 비어 있다
     * @param reason          탭이 뜨지 않는 까닭. 뜨면 null
     * @param multiMatchYears 짝 표가 둘 이상이라 뺀 해
     */
    public record Result(List<TableEdition> editions, Reason reason, Set<Integer> multiMatchYears) {

        private static Result none(Reason reason, Set<Integer> multiMatchYears) {
            return new Result(List.of(), reason, Set.copyOf(multiMatchYears));
        }

        /**
         * 탭이 뜨는지.
         *
         * @return 판이 둘 이상이면 참
         */
        public boolean hasTabs() {
            return editions.size() >= 2;
        }
    }
}

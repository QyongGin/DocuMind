package com.documind.documind.domain.chat;

import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse.Summary;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 같은 종류 문서의 두 해 판에서 같은 표를 짝짓는다(#299).
 *
 * <p>머리글이 비슷한 표 가운데 서로 하나뿐인 첫째일 때만 짝이다. 하나로 정해지지 않으면 짝이 없다(틀린 표보다 버튼이 없는
 * 쪽이 낫다). 표 제목이 같은 표가 있으면 그 가운데서만 고른다. 특정 문서나 표 번호를 조건으로 쓰지 않는다.</p>
 */
public final class TableMatcher {

    /**
     * 짝으로 볼 머리글 겹침의 최소. 대장의 여러 해 PDF에서 쟀다: 해마다 머리글이 조금씩 바뀐 같은 표는 0.58 이상,
     * 표가 하나씩인데 서로 다른 표인 쌍은 0.0, 같은 문서의 다른 표 94,181쌍 가운데 이 값 이상은 1.7%다.
     */
    static final double MIN_HEADER_OVERLAP = 0.5;

    private static final Pattern SEPARATOR_LINE = Pattern.compile("^\\s*\\|(\\s*:?-{3,}:?\\s*\\|)+\\s*$");
    private static final Pattern YEAR = Pattern.compile("20\\d{2}\\s*(?:학년도|년도|년)?");
    private static final Pattern NOT_HEADER_TEXT = Pattern.compile("[\\s|]+");

    private TableMatcher() {
    }

    /**
     * 다른 해 문서에서 같은 표를 찾는다.
     *
     * @param mine        표가 든 문서의 표 목록
     * @param tableNumber 찾을 표의 번호(mine 안)
     * @param theirs      다른 해 문서의 표 목록
     * @return 짝인 표의 번호(theirs 안). 하나로 정해지지 않으면 비어 있다
     */
    public static Optional<Integer> match(List<Summary> mine, int tableNumber, List<Summary> theirs) {
        Optional<Summary> target = mine.stream().filter(table -> table.tableNumber() == tableNumber).findFirst();
        if (target.isEmpty()) {
            return Optional.empty();
        }
        List<Summary> candidates = sameTitleOrAll(target.get(), theirs);
        List<Summary> rivals = sameTitleOrAll(target.get(), mine);
        return best(target.get(), candidates)
                // 서로 첫째인지: 저쪽에서 봐도 이 표가 하나뿐인 첫째여야 한다
                .filter(found -> best(found, rivals).filter(target.get()::equals).isPresent())
                .map(Summary::tableNumber);
    }

    private static List<Summary> sameTitleOrAll(Summary target, List<Summary> tables) {
        String title = titleKey(target);
        List<Summary> same = title.isEmpty() ? List.of()
                : tables.stream().filter(table -> title.equals(titleKey(table))).toList();
        return same.isEmpty() ? tables : same;
    }

    // 머리글이 가장 많이 겹치는 표. 같은 점수가 둘이면 정하지 않는다
    private static Optional<Summary> best(Summary target, List<Summary> tables) {
        double top = 0;
        Summary found = null;
        for (Summary table : tables) {
            double overlap = headerOverlap(target, table);
            if (overlap == top) {
                found = null;
            } else if (overlap > top) {
                top = overlap;
                found = table;
            }
        }
        return top >= MIN_HEADER_OVERLAP ? Optional.ofNullable(found) : Optional.empty();
    }

    // 머리글 글자 두 개 조각의 겹침(자카드). 공백과 칸 막대는 빼고 본다
    static double headerOverlap(Summary left, Summary right) {
        Set<String> a = grams(left);
        Set<String> b = grams(right);
        if (a.isEmpty() || b.isEmpty()) {
            return 0;
        }
        Set<String> shared = new HashSet<>(a);
        shared.retainAll(b);
        return (double) shared.size() / (a.size() + b.size() - shared.size());
    }

    private static Set<String> grams(Summary table) {
        Set<String> grams = new HashSet<>();
        for (String line : table.header() == null ? List.<String>of() : table.header()) {
            if (SEPARATOR_LINE.matcher(line).matches()) {
                continue;
            }
            for (String cell : line.split("\\|")) {
                String text = NOT_HEADER_TEXT.matcher(cell).replaceAll("");
                if (text.length() == 1) {
                    grams.add(text);
                }
                for (int i = 0; i + 2 <= text.length(); i++) {
                    grams.add(text.substring(i, i + 2));
                }
            }
        }
        return grams;
    }

    // 연도와 공백, 차례 번호를 뺀 표 제목(섹션 경로의 끝 제목)
    private static String titleKey(Summary table) {
        String section = AnswerTable.sectionOf(table.title());
        return YEAR.matcher(section).replaceAll("").replaceAll("\\s", "");
    }
}

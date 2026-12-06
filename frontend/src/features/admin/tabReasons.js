// 해 탭이 안 뜨는 까닭(판 찾기 EditionFinder.Reason). 묶음 상세 tabs.reasons와 미리 보기 lost[].reason은
// 판 찾기 이름(YEAR_MISSING, NO_OTHER_YEAR)을, 검사 TAB_TABLES는 명세 코드(NO_YEAR, NO_OTHER_YEAR_DOC)를 쓴다.
// 같은 까닭은 화면에서 같은 글로 보인다.
const TAB_REASONS = {
  NO_GROUP: '묶음 없음',
  YEAR_MISSING: '학년도 빔',
  NO_YEAR: '학년도 빔',
  REVIEW_PENDING: '검토 대기',
  NO_OTHER_YEAR: '다른 해 문서 없음',
  NO_OTHER_YEAR_DOC: '다른 해 문서 없음',
  NO_MATCH: '짝 표 없음',
  MULTI_MATCH_IN_YEAR: '같은 해 문서 여럿',
}

export function tabReasonText(code) {
  return TAB_REASONS[code] ?? code
}

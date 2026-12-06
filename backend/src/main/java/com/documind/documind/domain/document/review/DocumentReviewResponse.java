package com.documind.documind.domain.document.review;

import com.documind.documind.domain.document.DocumentProcessingStatus;
import com.documind.documind.domain.document.DocumentReviewStatus;

import java.util.List;
import java.util.Map;

/**
 * 검토 화면 전체(#358, GET /api/admin/documents/{id}/review). 열린 검토가 없으면 {@code review}가 null이다.
 *
 * @param document    문서
 * @param current     지금 반영된 값
 * @param review      열린 검토. 없으면 null
 * @param tables      표마다 앞뒤 줄(AI 서버 table-context를 매번 읽음)
 * @param tablesError 표를 읽지 못했을 때 화면에 보일 문구. 읽었으면 null
 * @param editable    고칠 수 있는 것
 */
public record DocumentReviewResponse(DocumentView document, CurrentView current, ReviewView review,
                                     List<TableView> tables, String tablesError, Editable editable) {

    /**
     * 문서.
     *
     * @param id               문서 번호
     * @param originalName     원본 파일 이름
     * @param reviewStatus     검토 상태. 검토를 거치지 않은 문서는 null
     * @param processingStatus 처리 상태
     * @param hasStoredFile    원본이 서버에 있는지
     * @param searchExcluded   지금 검색 제외인지
     * @param originTitle      게시 제목
     * @param sourcePostedAt   게시일(YYYY-MM-DD)
     */
    public record DocumentView(Long id, String originalName, DocumentReviewStatus reviewStatus,
                               DocumentProcessingStatus processingStatus, boolean hasStoredFile, boolean searchExcluded,
                               String originTitle, String sourcePostedAt) {
    }

    /**
     * 지금 반영된 값(DB).
     *
     * @param groupKey       묶음 값
     * @param academicYear   학년도
     * @param yearPrimary    대표 문서인지
     * @param searchExcluded 검색 제외인지
     * @param notesLedger    반영된 대장(AI 서버에 보내는 대장 JSON 모양). 없으면 null
     */
    public record CurrentView(String groupKey, Integer academicYear, boolean yearPrimary, boolean searchExcluded,
                              Map<String, Object> notesLedger) {
    }

    /**
     * 열린 검토.
     *
     * @param id               검토 번호
     * @param state            열림, 닫힘
     * @param decision         결정. 결정 전이면 null
     * @param method           후보를 낸 방법
     * @param draftVersion     초안 판 번호(저장 때 그대로 보냄)
     * @param candidatesStatus 후보 만들기 상태(화면이 끝남을 이 칸으로 안다)
     * @param candidatesError  후보 만들기 실패 문구
     * @param candidates       후보. 만든 적이 없으면 null
     * @param draft            초안. 주석 줄은 지금 원문 줄 번호
     */
    public record ReviewView(Long id, DocumentReview.State state, DocumentReview.Decision decision,
                             DocumentReview.Method method, int draftVersion,
                             DocumentReview.CandidatesStatus candidatesStatus, String candidatesError,
                             CandidatesView candidates, DraftView draft) {
    }

    /**
     * 후보.
     *
     * @param group              묶음 후보
     * @param yearChosen         고른 학년도
     * @param year               학년도 후보 전부
     * @param notesInheritedFrom 대장을 물려받은 지난 판
     */
    public record CandidatesView(List<ReviewCandidates.GroupCandidate> group, ReviewCandidates.YearChoice yearChosen,
                                 List<ReviewCandidates.YearCandidate> year,
                                 ReviewCandidates.InheritedFrom notesInheritedFrom) {
    }

    /**
     * 초안.
     *
     * @param groupKey     묶음 값
     * @param memberIds    같은 묶음에 있을 다른 문서
     * @param academicYear 학년도
     * @param yearPrimary  대표 문서인지
     * @param searchable   승인 뒤 검색에 넣을지
     * @param notes        표 주석. 정하지 않았으면 null
     */
    public record DraftView(String groupKey, List<Long> memberIds, Integer academicYear, boolean yearPrimary,
                            boolean searchable, NotesView notes) {
    }

    /**
     * 초안 표 주석.
     *
     * @param afterReviewed  주석을 대장으로 정하는지
     * @param beforeReviewed 범례를 대장으로 정하는지
     * @param tables         표 번호마다 {@code {"after": [줄 번호], "before": [줄 번호]}}
     */
    public record NotesView(boolean afterReviewed, boolean beforeReviewed,
                            Map<Integer, Map<String, List<Integer>>> tables) {
    }

    /**
     * 표 하나.
     *
     * @param tableNumber   표 번호
     * @param title         표 제목
     * @param rowsTotal     표 행 수
     * @param header        짝 찾기용 머리 줄
     * @param headRows      표 머리와 앞쪽 행
     * @param linesBefore   표 앞 줄(범례 후보)
     * @param linesAfter    표 뒤 줄(주석 후보)
     * @param inheritedFrom 물려받은 지난 판 표. 없으면 null
     */
    public record TableView(int tableNumber, String title, int rowsTotal, List<String> header, List<String> headRows,
                            List<LineView> linesBefore, List<LineView> linesAfter, TableRef inheritedFrom) {
    }

    /**
     * 표 앞이나 뒤 줄 하나.
     *
     * @param n         원문 순서(1부터)
     * @param text      줄 글자
     * @param key       줄 비교 글자(AI 서버 값)
     * @param repeats   같은 문서 다른 표의 같은 쪽에 똑같이 나온 수
     * @param candidate 후보인지
     * @param source    후보 출처(INHERITED, RULE). 후보가 아니면 null
     * @param current   지금 반영된 대장에 있는지
     */
    public record LineView(int n, String text, String key, int repeats, boolean candidate, String source,
                           boolean current) {
    }

    /**
     * 다른 문서의 표.
     *
     * @param documentId  문서 번호
     * @param tableNumber 표 번호
     */
    public record TableRef(Long documentId, int tableNumber) {
    }

    /**
     * 고칠 수 있는 것.
     *
     * @param notes  표 주석을 고칠 수 있는지(원본이 서버에 있어야 다시 색인할 수 있음)
     * @param reason 고칠 수 없는 까닭(ORIGINAL_FILE_MISSING). 고칠 수 있으면 null
     */
    public record Editable(boolean notes, String reason) {
    }
}

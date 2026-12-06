package com.documind.documind.domain.document.change;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentProcessingStatus;
import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.change.DocumentChangeItem.Field;
import com.documind.documind.domain.document.notes.NotesLedger;
import com.documind.documind.domain.document.notes.NotesLedgerRepository;
import com.documind.documind.domain.document.notes.TableNote;
import com.documind.documind.domain.document.notes.TableNoteRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 반영의 DB 쪽(#350): 문서 값을 읽어 글 값으로 만들고, 목표 값을 문서와 대장 표에 쓴다. 부르는 쪽 트랜잭션 안에서 돈다.
 *
 * <p>쓰는 차례가 중요하다: ① 검토 대기로 두기(묶음과 검색 제외를 함께 바꾸므로 먼저) ② 묶음, 학년도, 검색 제외, 대장,
 * 대표 끄기 ③ 플러시 ④ 대표 켜기(같은 해 대표 하나를 지키는 DB 유일 색인이 잠깐이라도 겹치지 않게) ⑤ 일괄 갱신(처리 중,
 * 검토 상태 비우기). ⑤는 엔티티를 거치지 않으므로 맨 끝이다.</p>
 */
@Component
@RequiredArgsConstructor
class DocumentChangeWriter {

    private final NotesLedgerRepository ledgerRepository;
    private final TableNoteRepository noteRepository;
    private final ChangeDocumentRepository documentRepository;
    private final EntityManager entityManager;

    /**
     * 문서의 지금 값을 칸마다 글로 읽는다.
     *
     * @param document 문서
     * @return 지금 값
     */
    State read(Document document) {
        LedgerSnapshot ledger = ledgerRepository.findById(document.getId())
                .map(found -> LedgerSnapshot.read(found,
                        noteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(document.getId())))
                .orElse(null);
        Map<Field, String> values = new EnumMap<>(Field.class);
        values.put(Field.GROUP_KEY, document.getGroupKey());
        values.put(Field.ACADEMIC_YEAR, document.getAcademicYear() == null ? null : document.getAcademicYear().toString());
        values.put(Field.YEAR_PRIMARY, Boolean.toString(document.isYearPrimary()));
        values.put(Field.SEARCH_EXCLUDED, Boolean.toString(document.isSearchExcluded()));
        values.put(Field.NOTES_LEDGER, ledger == null ? null : ledger.toItemJson());
        values.put(Field.REVIEW_STATUS, document.getReviewStatus() == null ? null : document.getReviewStatus().name());
        return new State(values);
    }

    /**
     * 여러 문서에 목표 값을 쓴다.
     *
     * @param documents      잠근 문서(번호로 찾음)
     * @param targets        문서마다 가질 값
     * @param deferApproval  참이면 「승인됨」을 쓰지 않는다(색인이 모두 성공한 뒤 {@link #approve}로 쓴다)
     * @return 검토 상태를 비울 문서 번호. 트랜잭션 끝에 {@link #finish}로 넘긴다
     */
    List<Long> write(Map<Long, Document> documents, List<ChangeTarget> targets, boolean deferApproval) {
        List<Document> primaries = new ArrayList<>();
        List<Long> clearReview = new ArrayList<>();
        for (ChangeTarget target : targets) {
            Document document = documents.get(target.documentId());
            if (writeOne(document, target, deferApproval)) {
                primaries.add(document);
            }
            if (target.has(Field.REVIEW_STATUS) && target.values().get(Field.REVIEW_STATUS) == null
                    && document.getReviewStatus() != null) {
                clearReview.add(document.getId());
            }
        }
        entityManager.flush();
        primaries.forEach(Document::choosePrimary);
        entityManager.flush();
        return clearReview;
    }

    /**
     * 행위 메서드가 없는 두 칸을 일괄 갱신한다. 그 트랜잭션에서 문서 엔티티를 더 고치지 않는 맨 끝에 부른다.
     *
     * @param reindexing  처리 상태를 「처리 중」으로 둘 문서 번호
     * @param clearReview 검토 상태를 비울 문서 번호
     */
    void finish(List<Long> reindexing, List<Long> clearReview) {
        if (!reindexing.isEmpty()) {
            documentRepository.updateProcessingStatus(reindexing, DocumentProcessingStatus.PROCESSING);
        }
        if (!clearReview.isEmpty()) {
            documentRepository.clearReviewStatus(clearReview);
        }
    }

    /**
     * 미뤄 둔 「승인됨」을 쓴다(색인이 모두 성공한 뒤).
     *
     * @param document 문서
     */
    void approve(Document document) {
        if (document.getReviewStatus() != DocumentReviewStatus.APPROVED) {
            document.approveReview();
        }
    }

    /**
     * 대장을 쓴 반영 번호를 남긴다(반영 기록을 저장한 뒤 부른다).
     *
     * @param documentId 문서
     * @param changeId   반영
     */
    void stampLedger(Long documentId, Long changeId) {
        ledgerRepository.findById(documentId).ifPresent(ledger ->
                ledger.update(ledger.isAfterReviewed(), ledger.isBeforeReviewed(), ledger.getOrigin(), changeId));
    }

    // 문서 하나. 대표 켜기는 플러시 뒤로 미루므로 켜야 하면 참을 돌려준다
    private boolean writeOne(Document document, ChangeTarget target, boolean deferApproval) {
        Map<Field, String> values = target.values();
        if (target.has(Field.REVIEW_STATUS)) {
            writeReviewStatus(document, values.get(Field.REVIEW_STATUS), deferApproval);
        }
        if (target.has(Field.GROUP_KEY)) {
            document.changeGroupKey(values.get(Field.GROUP_KEY));
        }
        if (target.has(Field.ACADEMIC_YEAR)) {
            String year = values.get(Field.ACADEMIC_YEAR);
            document.changeAcademicYear(year == null ? null : Integer.valueOf(year));
        }
        if (target.has(Field.SEARCH_EXCLUDED)) {
            document.changeSearchExcluded(Boolean.parseBoolean(values.get(Field.SEARCH_EXCLUDED)));
        }
        if (target.has(Field.NOTES_LEDGER)) {
            writeLedger(document.getId(), LedgerSnapshot.fromItemJson(values.get(Field.NOTES_LEDGER)));
        }
        if (!target.has(Field.YEAR_PRIMARY)) {
            return false;
        }
        boolean primary = Boolean.parseBoolean(values.get(Field.YEAR_PRIMARY));
        if (!primary) {
            document.clearPrimary();
        }
        return primary && !document.isYearPrimary();
    }

    // 검토 상태. 비우기(null)는 행위 메서드가 없어 write() 끝의 일괄 갱신이 한다
    private void writeReviewStatus(Document document, String value, boolean deferApproval) {
        DocumentReviewStatus status = value == null ? null : DocumentReviewStatus.valueOf(value);
        if (status == null || status == document.getReviewStatus()) {
            return;
        }
        switch (status) {
            case PENDING -> document.markPendingReview();
            case APPROVED -> {
                if (!deferApproval) {
                    document.approveReview();
                }
            }
            case REJECTED -> {
                if (document.getReviewStatus() != DocumentReviewStatus.PENDING) {
                    document.markPendingReview();
                }
                document.rejectReview();
            }
        }
    }

    // 대장을 통째로 바꾼다. 줄을 지우고 플러시한 뒤 넣는다(Hibernate는 넣기를 지우기보다 먼저 해 유일 색인에 걸린다)
    private void writeLedger(Long documentId, LedgerSnapshot ledger) {
        List<TableNote> old = noteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(documentId);
        noteRepository.deleteAll(old);
        noteRepository.flush();
        NotesLedger found = ledgerRepository.findById(documentId).orElse(null);
        if (ledger == null) {
            if (found != null) {
                ledgerRepository.delete(found);
            }
            return;
        }
        if (found == null) {
            ledgerRepository.save(NotesLedger.of(documentId, ledger.afterReviewed(), ledger.beforeReviewed(),
                    ledger.origin(), null));
        } else {
            found.update(ledger.afterReviewed(), ledger.beforeReviewed(), ledger.origin(), null);
        }
        ledgerRepository.flush();
        noteRepository.saveAll(ledger.toNotes(documentId));
    }

    /**
     * 문서 하나의 칸별 글 값. 대장은 기록 JSON 글이고, 견줄 때는 출처를 뺀 색인 JSON으로 본다.
     *
     * @param values 칸마다 글 값
     */
    record State(Map<Field, String> values) {

        /**
         * 두 값이 색인과 DB에서 같은 뜻인지. 대장은 줄 출처와 넣은 길이 달라도 줄과 reviewed가 같으면 같다.
         *
         * @param field 칸
         * @param other 견줄 글 값
         * @return 같으면 참
         */
        boolean same(Field field, String other) {
            String mine = values.get(field);
            if (field == Field.NOTES_LEDGER) {
                return Objects.equals(indexJson(mine), indexJson(other));
            }
            return Objects.equals(mine, other);
        }

        private static String indexJson(String itemJson) {
            LedgerSnapshot ledger = LedgerSnapshot.fromItemJson(itemJson);
            return ledger == null ? null : ledger.toIndexJson();
        }
    }
}

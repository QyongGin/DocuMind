package com.documind.documind.domain.document.notes;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.change.DocumentChange;
import com.documind.documind.domain.document.change.DocumentChangeItem;
import com.documind.documind.domain.document.change.DocumentChangeItemRepository;
import com.documind.documind.domain.document.change.DocumentChangeRepository;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 지금 주석 대장 파일을 DB({@code notes_ledgers}, {@code table_notes})로 옮긴다(#349, 도구 전용).
 *
 * <p>서비스 색인에는 이미 그 대장으로 들어가 있으므로 다시 색인하지 않는다. 이미 대장이 있는 문서는 덮어써서 같은 파일을
 * 두 번 넣어도 결과가 같다. 넣을 때마다 반영 기록(kind IMPORT) 하나와 문서마다 대장 전후 값 항목을 남긴다.</p>
 */
@Service
@RequiredArgsConstructor
public class NotesLedgerImportService {

    static final int MAX_DOCUMENTS = 200;
    private static final String IMPORTED = "IMPORTED";

    private final DocumentRepository documentRepository;
    private final UserRepository userRepository;
    private final NotesLedgerRepository notesLedgerRepository;
    private final TableNoteRepository tableNoteRepository;
    private final DocumentChangeRepository documentChangeRepository;
    private final DocumentChangeItemRepository documentChangeItemRepository;
    private final ObjectMapper objectMapper;

    /**
     * 대장을 넣는다. 모양이 하나라도 틀리면 아무것도 넣지 않는다.
     *
     * @param request  넣을 대장
     * @param username 부른 관리자 계정명(반영 기록의 만든 사람)
     * @return 넣은 문서 수, 줄 수, 없는 문서 번호
     * @throws CustomException 요청이나 대장 모양이 틀리면 NOTES_LEDGER_INVALID(detail에 칸이나 문서 번호)
     */
    @Transactional
    public NotesLedgerImportResponse importLedgers(NotesLedgerImportRequest request, String username) {
        Map<Long, NotesLedgerJson> ledgers = parseRequest(request);
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new CustomException(ErrorCode.USER_NOT_FOUND));

        Set<Long> liveIds = documentRepository.findAllById(ledgers.keySet()).stream()
                .filter(Document::getIsActive)
                .map(Document::getId)
                .collect(Collectors.toSet());
        List<Long> foundIds = ledgers.keySet().stream().filter(liveIds::contains).toList();
        List<Long> missingIds = ledgers.keySet().stream().filter(id -> !liveIds.contains(id)).toList();

        // 지우기(TableNoteRepository.deleteAllByDocumentId)가 영속성 컨텍스트를 비우므로 전 값을 먼저 읽고, 지운 뒤에 새로 쓴다
        Map<Long, String> beforeValues = currentLedgerJson(foundIds);
        foundIds.forEach(tableNoteRepository::deleteAllByDocumentId);

        DocumentChange change = documentChangeRepository.save(DocumentChange.start(
                DocumentChange.Kind.IMPORT, DocumentChange.Method.DB_ONLY, toJson(request), user.getId()));
        Map<Long, NotesLedger> existing = notesLedgerRepository.findAllByDocumentIdIn(foundIds).stream()
                .collect(Collectors.toMap(NotesLedger::getDocumentId, Function.identity()));
        int afterLines = 0;
        int beforeLines = 0;
        for (Long documentId : foundIds) {
            NotesLedgerJson ledger = ledgers.get(documentId);
            saveLedger(existing.get(documentId), documentId, ledger, change.getId());
            tableNoteRepository.saveAll(ledger.toTableNotes(documentId, TableNote.Source.IMPORTED));
            documentChangeItemRepository.save(DocumentChangeItem.of(change.getId(), documentId,
                    DocumentChangeItem.Field.NOTES_LEDGER, beforeValues.get(documentId), ledger.toJson(),
                    DocumentChangeItem.IndexStatus.SKIPPED));
            afterLines += ledger.afterLineCount();
            beforeLines += ledger.beforeLineCount();
        }
        change.markApplied();
        return new NotesLedgerImportResponse(change.getId(), foundIds.size(), afterLines, beforeLines, missingIds);
    }

    // 요청 칸과 대장 모양을 모두 검사한다(문서 번호 순서는 요청 순서)
    private Map<Long, NotesLedgerJson> parseRequest(NotesLedgerImportRequest request) {
        if (!IMPORTED.equals(request.origin())) {
            throw invalid("대장 출처는 IMPORTED만 받아요.", Map.of("field", "origin"));
        }
        if (!Boolean.TRUE.equals(request.alreadyIndexed())) {
            throw invalid("이미 색인에 들어간 대장만 넣을 수 있어요(다시 색인하지 않음).", Map.of("field", "alreadyIndexed"));
        }
        if (!(request.ledgers() instanceof Map<?, ?> raw) || raw.isEmpty() || raw.size() > MAX_DOCUMENTS) {
            throw invalid("대장은 한 번에 1~" + MAX_DOCUMENTS + "문서를 보내요.", Map.of("field", "ledgers"));
        }
        Map<Long, NotesLedgerJson> ledgers = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            Long documentId = documentId(entry.getKey());
            try {
                ledgers.put(documentId, NotesLedgerJson.parse(entry.getValue()));
            } catch (IllegalArgumentException e) {
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("documentId", documentId);
                detail.put("reason", e.getMessage());
                throw invalid(ErrorCode.NOTES_LEDGER_INVALID.getMessage(), detail);
            }
        }
        return ledgers;
    }

    private static Long documentId(Object key) {
        try {
            long id = Long.parseLong(String.valueOf(key).strip());
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // 아래에서 같은 오류로 알린다
        }
        throw invalid("문서 번호가 양의 정수가 아니에요: " + key, Map.of("field", "ledgers"));
    }

    // 문서마다 지금 반영된 대장 JSON 글. 대장 행이 없으면 값이 없다(변경 기록의 전 값 NULL)
    private Map<Long, String> currentLedgerJson(List<Long> documentIds) {
        Map<Long, String> values = new HashMap<>();
        for (NotesLedger ledger : notesLedgerRepository.findAllByDocumentIdIn(documentIds)) {
            List<TableNote> notes = tableNoteRepository
                    .findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(ledger.getDocumentId());
            values.put(ledger.getDocumentId(), NotesLedgerJson.of(ledger, new ArrayList<>(notes)).toJson());
        }
        return values;
    }

    private void saveLedger(NotesLedger existing, Long documentId, NotesLedgerJson ledger, Long changeId) {
        if (existing != null) {
            existing.update(ledger.afterReviewed(), ledger.beforeReviewed(), NotesLedger.Origin.IMPORTED, changeId);
            return;
        }
        notesLedgerRepository.save(NotesLedger.of(documentId, ledger.afterReviewed(), ledger.beforeReviewed(),
                NotesLedger.Origin.IMPORTED, changeId));
    }

    private String toJson(NotesLedgerImportRequest request) {
        try {
            return objectMapper.writeValueAsString(request);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("대장 넣기 요청을 JSON으로 만들지 못했습니다.", e);
        }
    }

    private static CustomException invalid(String message, Map<String, Object> detail) {
        return new CustomException(ErrorCode.NOTES_LEDGER_INVALID, message, detail);
    }
}

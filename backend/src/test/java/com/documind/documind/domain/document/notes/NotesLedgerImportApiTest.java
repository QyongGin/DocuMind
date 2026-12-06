package com.documind.documind.domain.document.notes;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentSource;
import com.documind.documind.domain.document.change.DocumentChange;
import com.documind.documind.domain.document.change.DocumentChangeItem;
import com.documind.documind.domain.document.change.DocumentChangeItemRepository;
import com.documind.documind.domain.document.change.DocumentChangeRepository;
import com.documind.documind.global.auth.JwtProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 주석 대장 넣기 API(#349): 도구가 지금 대장 파일을 DB로 옮긴다. 두 번 넣어도 결과가 같고, 줄 순서를 지킨다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class NotesLedgerImportApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private NotesLedgerRepository notesLedgerRepository;

    @Autowired
    private TableNoteRepository tableNoteRepository;

    @Autowired
    private DocumentChangeRepository documentChangeRepository;

    @Autowired
    private DocumentChangeItemRepository documentChangeItemRepository;

    @Autowired
    private JwtProvider jwtProvider;

    private User admin;
    private Document scholarship;
    private Document calendar;

    @BeforeEach
    void setUp() {
        admin = userRepository.save(User.create("admin", "encoded-password", User.Role.ADMIN));
        scholarship = documentRepository.save(Document.create(admin, null, "a.pdf", "가나대학_장학금_안내.pdf", 10L,
                "application/pdf", DocumentSource.EMPTY, "a".repeat(64)));
        calendar = documentRepository.save(Document.create(admin, null, "b.pdf", "가나대학_학사일정.pdf", 10L,
                "application/pdf", DocumentSource.EMPTY, "b".repeat(64)));
    }

    @AfterEach
    void tearDown() {
        tableNoteRepository.deleteAll();
        notesLedgerRepository.deleteAll();
        documentChangeItemRepository.deleteAll();
        documentChangeRepository.deleteAll();
        documentRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    @DisplayName("대장 넣기 - 대장과 줄을 원문 순서로 넣고, 반영 기록 하나와 문서마다 전후 값을 남긴다")
    void importLedgers_storesLinesInOrder() throws Exception {
        mockMvc.perform(put("/api/admin/notes-ledgers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody())
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.documents", is(2)))
                .andExpect(jsonPath("$.data.afterLines", is(3)))
                .andExpect(jsonPath("$.data.beforeLines", is(1)))
                .andExpect(jsonPath("$.data.missingDocumentIds", contains(987654)));

        NotesLedger ledger = notesLedgerRepository.findById(scholarship.getId()).orElseThrow();
        assertTrue(ledger.isAfterReviewed());
        assertTrue(ledger.isBeforeReviewed());
        assertEquals(NotesLedger.Origin.IMPORTED, ledger.getOrigin());
        List<String> lines = tableNoteRepository
                .findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(scholarship.getId()).stream()
                .map(note -> note.getTableNumber() + ":" + note.getSide() + ":" + note.getLineOrder() + ":"
                        + note.getLineText() + ":" + note.getSource())
                .toList();
        assertEquals(List.of(
                "1:AFTER:0:※ 장학금은 중복하여 받을 수 없음:IMPORTED",
                "1:AFTER:1:※ 성적은 직전 학기 기준임:IMPORTED",
                "1:BEFORE:0:(단위: 원):IMPORTED",
                "3:AFTER:0:※ 일정은 바뀔 수 있음:IMPORTED"), lines);

        NotesLedger calendarLedger = notesLedgerRepository.findById(calendar.getId()).orElseThrow();
        assertFalse(calendarLedger.isAfterReviewed());
        assertFalse(calendarLedger.isBeforeReviewed());

        DocumentChange change = documentChangeRepository.findAll().get(0);
        assertEquals(DocumentChange.Kind.IMPORT, change.getKind());
        assertEquals(DocumentChange.Method.DB_ONLY, change.getMethod());
        assertEquals(DocumentChange.Status.APPLIED, change.getStatus());
        assertEquals(change.getId(), ledger.getChangeId());
        List<DocumentChangeItem> items = documentChangeItemRepository.findAllByChangeIdOrderByIdAsc(change.getId());
        assertEquals(2, items.size());
        DocumentChangeItem item = items.stream()
                .filter(candidate -> candidate.getDocumentId().equals(scholarship.getId())).findFirst().orElseThrow();
        assertEquals(DocumentChangeItem.Field.NOTES_LEDGER, item.getField());
        assertEquals(DocumentChangeItem.IndexStatus.SKIPPED, item.getIndexStatus());
        assertEquals(null, item.getBeforeValue());
        assertEquals("{\"reviewed\":{\"after\":true,\"before\":true},\"tables\":{"
                + "\"1\":{\"after\":[\"※ 장학금은 중복하여 받을 수 없음\",\"※ 성적은 직전 학기 기준임\"],\"before\":[\"(단위: 원)\"]},"
                + "\"3\":{\"after\":[\"※ 일정은 바뀔 수 있음\"],\"before\":[]}}}", item.getAfterValue());
    }

    @Test
    @DisplayName("대장 넣기 - 같은 대장을 두 번 넣어도 줄 수와 순서가 같고, 둘째 기록의 전 값은 첫째의 뒤 값이다")
    void importLedgers_isIdempotent() throws Exception {
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(put("/api/admin/notes-ledgers")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestBody())
                            .header("Authorization", bearer()))
                    .andExpect(status().isOk());
        }

        assertEquals(4, tableNoteRepository.count());
        assertEquals(2, notesLedgerRepository.count());
        List<DocumentChange> changes = documentChangeRepository.findAll();
        assertEquals(2, changes.size());
        DocumentChangeItem first = itemOf(changes.get(0).getId(), scholarship.getId());
        DocumentChangeItem second = itemOf(changes.get(1).getId(), scholarship.getId());
        assertEquals(first.getAfterValue(), second.getBeforeValue());
        assertEquals(first.getAfterValue(), second.getAfterValue());
        assertEquals(changes.get(1).getId(), notesLedgerRepository.findById(scholarship.getId()).orElseThrow().getChangeId());
    }

    @Test
    @DisplayName("대장 넣기 - 다시 넣으면 빠진 표의 줄은 지워진다(덮어쓰기)")
    void importLedgers_overwritesExistingLines() throws Exception {
        mockMvc.perform(put("/api/admin/notes-ledgers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody())
                        .header("Authorization", bearer()))
                .andExpect(status().isOk());

        String smaller = """
                {"origin": "IMPORTED", "alreadyIndexed": true,
                 "ledgers": {"%d": {"reviewed": {"after": true}, "tables": {"3": {"after": ["※ 일정은 바뀔 수 있음"]}}}}}
                """.formatted(scholarship.getId());
        mockMvc.perform(put("/api/admin/notes-ledgers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(smaller)
                        .header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.afterLines", is(1)))
                .andExpect(jsonPath("$.data.beforeLines", is(0)))
                .andExpect(jsonPath("$.data.missingDocumentIds", empty()));

        assertEquals(1, tableNoteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(scholarship.getId()).size());
        assertFalse(notesLedgerRepository.findById(scholarship.getId()).orElseThrow().isBeforeReviewed());
    }

    @Test
    @DisplayName("대장 넣기 - 모양이 틀리면 400 NOTES_LEDGER_INVALID와 문서 번호를 detail에 싣고 아무것도 넣지 않는다")
    void importLedgers_rejectsInvalidShape() throws Exception {
        String[] invalidLedgers = {
                "[]",
                "{\"reviewed\": [], \"tables\": {}}",
                "{\"reviewed\": {\"after\": \"예\"}, \"tables\": {}}",
                "{\"tables\": []}",
                "{\"tables\": {\"가\": {\"after\": []}}}",
                "{\"tables\": {\"1\": []}}",
                "{\"tables\": {\"1\": {\"after\": \"※ 한 줄\"}}}",
                "{\"tables\": {\"1\": {\"after\": [1]}}}",
                "{\"tables\": {\"1\": {\"after\": [\"※ 가\"]}, \"01\": {\"after\": [\"※ 나\"]}}}"
        };
        for (String ledger : invalidLedgers) {
            String body = """
                    {"origin": "IMPORTED", "alreadyIndexed": true,
                     "ledgers": {"%d": {"tables": {}}, "%d": %s}}
                    """.formatted(calendar.getId(), scholarship.getId(), ledger);
            mockMvc.perform(put("/api/admin/notes-ledgers")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body)
                            .header("Authorization", bearer()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.success", is(false)))
                    .andExpect(jsonPath("$.code", is("NOTES_LEDGER_INVALID")))
                    .andExpect(jsonPath("$.detail.documentId", is(scholarship.getId().intValue())));
        }

        assertEquals(0, notesLedgerRepository.count());
        assertEquals(0, documentChangeRepository.count());
    }

    @Test
    @DisplayName("대장 넣기 - 문서 번호가 정수가 아니거나, 0개나 200개 넘게 보내거나, 출처가 IMPORTED가 아니면 400")
    void importLedgers_rejectsInvalidRequest() throws Exception {
        String notNumber = """
                {"origin": "IMPORTED", "alreadyIndexed": true, "ledgers": {"가나": {"tables": {}}}}
                """;
        String empty = """
                {"origin": "IMPORTED", "alreadyIndexed": true, "ledgers": {}}
                """;
        String tooMany = """
                {"origin": "IMPORTED", "alreadyIndexed": true, "ledgers": {%s}}
                """.formatted(IntStream.rangeClosed(1, 201)
                .mapToObj(id -> "\"" + id + "\": {\"tables\": {}}")
                .collect(Collectors.joining(", ")));
        String reviewOrigin = """
                {"origin": "REVIEW", "alreadyIndexed": true, "ledgers": {"%d": {"tables": {}}}}
                """.formatted(scholarship.getId());
        String notIndexed = """
                {"origin": "IMPORTED", "alreadyIndexed": false, "ledgers": {"%d": {"tables": {}}}}
                """.formatted(scholarship.getId());
        for (String body : List.of(notNumber, empty, tooMany, reviewOrigin, notIndexed)) {
            mockMvc.perform(put("/api/admin/notes-ledgers")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body)
                            .header("Authorization", bearer()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code", is("NOTES_LEDGER_INVALID")));
        }
        assertEquals(0, documentChangeRepository.count());
    }

    private DocumentChangeItem itemOf(Long changeId, Long documentId) {
        return documentChangeItemRepository.findAllByChangeIdOrderByIdAsc(changeId).stream()
                .filter(item -> item.getDocumentId().equals(documentId)).findFirst().orElseThrow();
    }

    private String requestBody() {
        return """
                {"origin": "IMPORTED", "alreadyIndexed": true,
                 "ledgers": {
                   "%d": {"reviewed": {"after": true, "before": true},
                          "tables": {"3": {"after": ["※ 일정은 바뀔 수 있음"], "before": []},
                                     "1": {"after": ["※ 장학금은 중복하여 받을 수 없음", "※ 성적은 직전 학기 기준임"],
                                           "before": ["(단위: 원)"]},
                                     "2": {"after": [], "before": null}}},
                   "%d": {"reviewed": {}, "tables": {}},
                   "987654": {"tables": {"1": {"after": ["※ 없는 문서"]}}}
                 }}
                """.formatted(scholarship.getId(), calendar.getId());
    }

    private String bearer() {
        return "Bearer " + jwtProvider.generateToken(admin.getUsername(), admin.getRole().name(), admin.getId());
    }
}

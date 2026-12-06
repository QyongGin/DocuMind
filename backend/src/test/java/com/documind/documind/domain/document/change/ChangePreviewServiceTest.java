package com.documind.documind.domain.document.change;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentEdition;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentReviewStatus;
import com.documind.documind.domain.document.DocumentSource;
import com.documind.documind.domain.document.EditionFinder.Reason;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse;
import com.documind.documind.global.infra.fastapi.FastApiDocumentTablesResponse.Summary;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/**
 * 반영 미리 보기(#351, 6-7절): 바꾸기 전과 뒤의 해 탭 수, 얻는 표와 잃는 표, 까닭, 경고. DB를 바꾸지 않는다.
 * 데이터는 지어낸 학교(가나대학)다.
 */
@SpringBootTest
@ActiveProfiles("test")
class ChangePreviewServiceTest {

    private static final String GROUP = "가나대학 학사일정";
    private static final String OLD = "가나대학 옛 학사일정";
    private static final List<Summary> CALENDAR = List.of(new Summary(1, "학사일정", List.of("|월|일정|비고|", "|---|---|---|")));

    @MockitoBean
    private FastApiClient fastApiClient;

    @Autowired
    private ChangePreviewService previewService;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private UserRepository userRepository;

    private User admin;

    @BeforeEach
    void setUp() {
        admin = userRepository.save(User.create("admin", "encoded-password", User.Role.ADMIN));
        when(fastApiClient.getDocumentTables(anyLong())).thenAnswer(invocation ->
                new FastApiDocumentTablesResponse(invocation.getArgument(0), CALENDAR, null));
    }

    @AfterEach
    void tearDown() {
        documentRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    @DisplayName("다른 묶음의 2025 문서를 옮겨 오면 두 표가 탭을 얻고, 묶음 문서 수와 DB는 그대로 센다")
    void moveIn_gainsTabs() {
        Document y2026 = save(GROUP, 2026);
        Document y2025 = save(OLD, 2025);
        save(OLD, 2024);
        Document other = save(OLD, 2023);

        ChangePreview preview = previewService.preview(List.of(ChangeTarget.of(y2025.getId()).groupKey(GROUP)));

        assertEquals(3, preview.tablesBefore());
        assertEquals(4, preview.tablesAfter());
        assertEquals(List.of(y2026.getId()), preview.gained().stream().map(ChangePreview.Table::documentId).toList());
        assertEquals(List.of(2026, 2025), preview.gained().get(0).years());
        assertEquals("학사일정", preview.gained().get(0).title());
        assertEquals(List.of(), preview.lost());
        assertEquals(3, preview.unchanged());
        assertEquals(List.of(new ChangePreview.Group(OLD, 3, 2), new ChangePreview.Group(GROUP, 1, 2)),
                preview.groups());
        assertEquals(OLD, documentRepository.findById(y2025.getId()).orElseThrow().getGroupKey());
        assertTrue(preview.warnings().isEmpty(), "남은 옛 묶음은 문서 둘이라 경고가 없다. other=" + other.getId());
    }

    @Test
    @DisplayName("같은 해 문서가 둘이 되면 그 해가 빠져 탭을 잃고, 까닭과 MULTI_MATCH_IN_YEAR 경고가 붙는다")
    void secondDocumentInYear_losesTabs() {
        Document y2026 = save(GROUP, 2026);
        save(GROUP, 2025);
        Document moved = save(OLD, 2025);
        save(OLD, 2024);

        ChangePreview preview = previewService.preview(List.of(ChangeTarget.of(moved.getId()).groupKey(GROUP)));

        ChangePreview.Table lost = preview.lost().stream()
                .filter(table -> table.documentId().equals(y2026.getId())).findFirst().orElseThrow();
        assertEquals(Reason.MULTI_MATCH_IN_YEAR, lost.reason());
        assertEquals(List.of(2026, 2025), lost.years());
        ChangePreview.Warning multi = preview.warnings().stream()
                .filter(warning -> warning.code() == ChangePreview.WarningCode.MULTI_MATCH_IN_YEAR)
                .findFirst().orElseThrow();
        assertEquals(GROUP, multi.groupKey());
        assertEquals(2025, multi.academicYear());
        assertTrue(preview.warnings().stream()
                .anyMatch(warning -> warning.code() == ChangePreview.WarningCode.GROUP_EMPTIED
                        && OLD.equals(warning.groupKey())));
    }

    @Test
    @DisplayName("GROUP_EMPTIED는 둘 이상이던 묶음이 하나가 될 때만: 새 묶음(0→1)과 원래 하나이던 묶음은 경고하지 않는다")
    void groupEmptied_onlyWhenShrinkingToOne() {
        Document alone = save(OLD, 2024);
        Document moved = save(GROUP, 2025);
        save(GROUP, 2026);
        save(GROUP, 2024);

        ChangePreview toNew = previewService.preview(List.of(ChangeTarget.of(moved.getId()).groupKey("가나대학 새 묶음")));
        ChangePreview single = previewService.preview(List.of(ChangeTarget.of(alone.getId()).academicYear(2023)));

        assertEquals(List.of(new ChangePreview.Group("가나대학 새 묶음", 0, 1), new ChangePreview.Group(GROUP, 3, 2)),
                toNew.groups());
        assertTrue(toNew.warnings().stream().noneMatch(w -> w.code() == ChangePreview.WarningCode.GROUP_EMPTIED));
        assertEquals(List.of(new ChangePreview.Group(OLD, 1, 1)), single.groups());
        assertTrue(single.warnings().isEmpty());
    }

    @Test
    @DisplayName("대표 문서를 고르면 빠졌던 해가 돌아와 탭을 얻는다")
    void choosePrimary_gainsTabs() {
        Document y2026 = save(GROUP, 2026);
        save(GROUP, 2025);
        Document primary = save(GROUP, 2025);

        ChangePreview preview = previewService.preview(List.of(ChangeTarget.of(primary.getId()).yearPrimary(true)));

        assertEquals(List.of(y2026.getId()), preview.gained().stream().map(ChangePreview.Table::documentId).toList());
        assertTrue(preview.warnings().isEmpty());
    }

    @Test
    @DisplayName("검토 대기 문서는 승인 전에는 판에 들지 않고, 승인 뒤 값으로 세면 들어온다. 학년도 없는 문서는 경고한다")
    void approvePending_andYearMissing() throws Exception {
        save(GROUP, 2026);
        Document pending = save(null, 2025);
        pending.markPendingReview();
        documentRepository.save(pending);
        Document noYear = save(GROUP, null);

        ChangePreview preview = previewService.preview(List.of(ChangeTarget.of(pending.getId()).groupKey(GROUP)
                .searchExcluded(false).reviewStatus(DocumentReviewStatus.APPROVED)));

        assertEquals(0, preview.tablesBefore());
        assertEquals(2, preview.tablesAfter());
        ChangePreview.Warning yearMissing = preview.warnings().stream()
                .filter(warning -> warning.code() == ChangePreview.WarningCode.YEAR_MISSING).findFirst().orElseThrow();
        assertEquals(noYear.getId(), yearMissing.documentId());

        JsonNode json = new ObjectMapper().readTree(preview.toJson());
        assertEquals(2, json.get("tablesAfter").asInt());
        assertEquals("YEAR_MISSING", json.get("warnings").get(0).get("code").asText());
        assertTrue(json.get("gained").get(0).get("reason") == null, "얻은 표에는 까닭 칸이 없다");
    }

    @Test
    @DisplayName("검토 대기로 돌리면 묶음이 비므로 그 묶음 문서 수가 줄고, 하나만 남으면 GROUP_EMPTIED다")
    void backToPending_leavesGroup() {
        Document y2026 = save(GROUP, 2026);
        Document y2025 = save(GROUP, 2025);

        ChangePreview preview = previewService.preview(List.of(ChangeTarget.of(y2025.getId())
                .reviewStatus(DocumentReviewStatus.PENDING)));

        assertEquals(List.of(new ChangePreview.Group(GROUP, 2, 1)), preview.groups());
        assertEquals(List.of(y2026.getId(), y2025.getId()),
                preview.lost().stream().map(ChangePreview.Table::documentId).toList());
        assertEquals(Reason.NO_GROUP, preview.lost().get(1).reason());
        assertTrue(preview.warnings().stream()
                .anyMatch(warning -> warning.code() == ChangePreview.WarningCode.GROUP_EMPTIED));
    }

    private Document save(String groupKey, Integer academicYear) {
        Document doc = Document.create(admin, null, "f.pdf", "가나대학 문서", 10L, "application/pdf",
                new DocumentSource(null, null, null, academicYear), null);
        doc.applyEdition(new DocumentEdition(groupKey, false));
        doc.completeProcessing(3, 10L);
        return documentRepository.save(doc);
    }
}

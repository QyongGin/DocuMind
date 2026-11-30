package com.documind.documind.domain.document;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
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
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 이미 올린 문서의 묶음 값 채우기 API와 같은 묶음 문서 찾기(#299). 데이터는 지어낸 학교(가나대학)다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DocumentGroupApiTest {

    private static final String PATH = "/api/admin/documents/groups";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private JwtProvider jwtProvider;

    private User admin;

    @BeforeEach
    void setUp() {
        admin = userRepository.save(User.create("admin", "encoded-password", User.Role.ADMIN));
        save("gana/2026", 2026, new DocumentEdition(null, true));
    }

    @AfterEach
    void tearDown() {
        documentRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    @DisplayName("묶음 값 API - 대장 ID로 채우고 없는 대장 ID를 돌려주며, 빈 값은 묶음에서 뺀다. 검색 제외는 바뀌지 않는다")
    void update_fillsGroupKey() throws Exception {
        perform("[{\"ledgerId\": \"gana/2026\", \"groupKey\": \"모집요강\"}, {\"ledgerId\": \"gana/none\", \"groupKey\": \"모집요강\"}]")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.updated", is(1)))
                .andExpect(jsonPath("$.data.missingLedgerIds", contains("gana/none")));
        Document saved = documentRepository.findAll().get(0);
        assertEquals("모집요강", saved.getGroupKey());
        assertTrue(saved.isSearchExcluded());

        perform("[{\"ledgerId\": \"gana/2026\", \"groupKey\": null}]").andExpect(status().isOk());
        assertNull(documentRepository.findAll().get(0).getGroupKey());
    }

    @Test
    @DisplayName("묶음 값 API - 형식이 틀린 칸이 있거나 비었으면 400이고 아무것도 바꾸지 않는다")
    void update_rejectsInvalid() throws Exception {
        perform("[{\"ledgerId\": \"gana/2026\", \"groupKey\": \"모집요강\"}, {\"ledgerId\": \"gana/2025\", \"groupKey\": \""
                + "가".repeat(201) + "\"}]")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", startsWith("문서 묶음 값")));
        perform("[{\"groupKey\": \"모집요강\"}]").andExpect(status().isBadRequest());
        perform("[]").andExpect(status().isBadRequest());
        assertNull(documentRepository.findAll().get(0).getGroupKey());
    }

    @Test
    @DisplayName("묶음 값 API - USER 권한 요청은 403을 반환한다")
    void update_userRole_returns403() throws Exception {
        mockMvc.perform(put(PATH).contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"ledgerId\": \"gana/2026\", \"groupKey\": \"모집요강\"}]")
                        .header("Authorization", bearer("user", User.Role.USER, 999L)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("같은 묶음 찾기 - 학년도 최근순이고 검색 제외 문서를 포함하며, 지운 문서와 학년도를 모르는 문서는 뺀다")
    void findsSameGroup() {
        DocumentEdition edition = new DocumentEdition("모집요강", false);
        save("g/2025", 2025, new DocumentEdition("모집요강", true));
        save("g/2027", 2027, edition);
        save("g/unknown", null, edition);
        save("g/other", 2027, new DocumentEdition("등록금", false));
        Document deleted = save("g/2024", 2024, edition);
        deleted.deactivate();
        documentRepository.save(deleted);

        assertEquals(List.of(2027, 2025), documentRepository
                .findAllByGroupKeyAndIsActiveTrueAndAcademicYearNotNullOrderByAcademicYearDescIdAsc("모집요강")
                .stream().map(Document::getAcademicYear).toList());
    }

    private ResultActions perform(String body) throws Exception {
        return mockMvc.perform(put(PATH).contentType(MediaType.APPLICATION_JSON).content(body)
                .header("Authorization", bearer(admin.getUsername(), User.Role.ADMIN, admin.getId())));
    }

    private Document save(String ledgerId, Integer academicYear, DocumentEdition edition) {
        Document document = Document.create(admin, null, "f.pdf", "문서.pdf", 10L, "application/pdf",
                new DocumentSource(ledgerId, null, null, academicYear), null);
        document.applyEdition(edition);
        return documentRepository.save(document);
    }

    private String bearer(String username, User.Role role, Long id) {
        return "Bearer " + jwtProvider.generateToken(username, role.name(), id);
    }
}

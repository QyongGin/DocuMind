package com.documind.documind.domain.document.change;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.auth.UserRepository;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentEdition;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentSource;
import com.documind.documind.global.auth.JwtProvider;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiMetadataPatchResponse;
import com.documind.documind.global.infra.fastapi.FastApiTableCardRebuildResponse;
import com.documind.documind.global.infra.fastapi.MetadataPatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 반영 기록 조회와 색인 맞추기 API(#350). 데이터는 지어낸 학교(가나대학)다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DocumentChangeApiTest {

    @MockitoBean
    private FastApiClient fastApiClient;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DocumentChangeService changeService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private DocumentChangeRepository changeRepository;

    @Autowired
    private DocumentChangeItemRepository itemRepository;

    @Autowired
    private JwtProvider jwtProvider;

    private User admin;
    private Document doc;

    @BeforeEach
    void setUp() {
        admin = userRepository.save(User.create("admin", "encoded-password", User.Role.ADMIN));
        doc = Document.create(admin, null, "f.pdf", "2026 장학금", 10L, "application/pdf",
                new DocumentSource(null, null, null, 2026), null);
        doc.applyEdition(new DocumentEdition("가나대학 장학금 안내", false));
        doc.completeProcessing(3, 10L);
        doc = documentRepository.save(doc);
        when(fastApiClient.patchMetadata(anyLong(), any(MetadataPatch.class)))
                .thenReturn(new FastApiMetadataPatchResponse("1", 3, Map.of(), List.of()));
        when(fastApiClient.rebuildTableCards(any()))
                .thenReturn(new FastApiTableCardRebuildResponse("success", 1, 1, 1, 1, List.of()));
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        // 뒤에서 도는 색인 맞추기가 끝난 뒤 지운다
        for (int i = 0; i < 100 && !changeRepository.findAllByStatus(DocumentChange.Status.APPLYING).isEmpty(); i++) {
            Thread.sleep(50);
        }
        itemRepository.deleteAll();
        changeRepository.deleteAll();
        documentRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    @DisplayName("반영 하나 조회 - 종류, 상태, 방법, 만든 관리자, 문서별 전후 값을 준다")
    void find_returnsChangeWithItems() throws Exception {
        ChangeResult result = changeService.apply(ChangeCommand.of(DocumentChange.Kind.PRIMARY, "{}", admin.getId(),
                List.of(ChangeTarget.of(doc.getId()).yearPrimary(true))));

        mockMvc.perform(get("/api/admin/changes/" + result.changeId()).header("Authorization", bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind", is("PRIMARY")))
                .andExpect(jsonPath("$.data.status", is("APPLIED")))
                .andExpect(jsonPath("$.data.method", is("DB_ONLY")))
                .andExpect(jsonPath("$.data.createdBy", is("admin")))
                .andExpect(jsonPath("$.data.preview", nullValue()))
                .andExpect(jsonPath("$.data.items[0].documentId", is(doc.getId().intValue())))
                .andExpect(jsonPath("$.data.items[0].field", is("YEAR_PRIMARY")))
                .andExpect(jsonPath("$.data.items[0].before", is("false")))
                .andExpect(jsonPath("$.data.items[0].after", is("true")))
                .andExpect(jsonPath("$.data.items[0].indexStatus", is("SKIPPED")));
    }

    @Test
    @DisplayName("반영 하나 조회 - 없는 번호는 404다")
    void find_unknown_returns404() throws Exception {
        mockMvc.perform(get("/api/admin/changes/987654").header("Authorization", bearer(admin)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message", is("반영 기록을 찾을 수 없어요.")));
    }

    @Test
    @DisplayName("색인 맞추기 - 202와 반영 번호를 주고, 문서 번호가 비었거나 200개를 넘으면 400이다")
    void syncIndex_acceptsAndValidates() throws Exception {
        mockMvc.perform(post("/api/admin/index-sync").header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"documentIds\": [" + doc.getId() + "]}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.status", is("APPLYING")))
                .andExpect(jsonPath("$.data.method", is("METADATA")));

        mockMvc.perform(post("/api/admin/index-sync").header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"documentIds\": []}"))
                .andExpect(status().isBadRequest());
        String tooMany = String.join(",", java.util.Collections.nCopies(201, String.valueOf(doc.getId())));
        mockMvc.perform(post("/api/admin/index-sync").header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"documentIds\": [" + tooMany + "]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("반영 API - USER 권한 요청은 403이다")
    void userRole_returns403() throws Exception {
        String user = "Bearer " + jwtProvider.generateToken("user", User.Role.USER.name(), 999L);
        mockMvc.perform(get("/api/admin/changes/1").header("Authorization", user))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/admin/index-sync").header("Authorization", user)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"documentIds\": [1]}"))
                .andExpect(status().isForbidden());
    }

    private String bearer(User user) {
        return "Bearer " + jwtProvider.generateToken(user.getUsername(), User.Role.ADMIN.name(), user.getId());
    }
}

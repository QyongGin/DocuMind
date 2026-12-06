package com.documind.documind.domain.document.change;

import com.documind.documind.domain.category.Category;
import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentRepository;
import com.documind.documind.domain.document.DocumentSource;
import com.documind.documind.domain.document.notes.NotesLedgerRepository;
import com.documind.documind.domain.document.notes.TableNoteRepository;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import com.documind.documind.global.infra.fastapi.FastApiClient;
import com.documind.documind.global.infra.fastapi.FastApiDocumentMetadata;
import com.documind.documind.global.infra.fastapi.FastApiTableCardRebuildResponse;
import com.documind.documind.global.infra.fastapi.FastApiUploadResponse;
import com.documind.documind.global.infra.fastapi.MetadataPatch;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.util.List;

/**
 * 문서 하나의 지금 DB 값을 색인에 넣는다(#350). 반영, 실패 때 앞 값으로 돌리기, 색인 맞추기가 모두 이것 하나를 쓴다.
 * 늘 DB를 읽어 넣으므로 같은 문서를 여러 번 넣어도 결과가 같다.
 *
 * <ul>
 *   <li>다시 색인: {@code DELETE /documents/{id}} 뒤 {@code POST /documents}. 같은 번호로 POST만 하면 AI 서버가 옛 항목을
 *       지우지 않고 색인 저장소가 같은 항목 번호를 조용히 무시해 옛 글이 남는다</li>
 *   <li>메타데이터: {@code PATCH /documents/{id}/metadata}. 학년도를 보냈으면 표 소개 글 글자에도 학년도가 들어가므로
 *       {@code POST /table-cards/rebuild}로 그 문서의 소개 글을 다시 만든다</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
class ChangeIndexer {

    private final FastApiClient fastApiClient;
    private final DocumentRepository documentRepository;
    private final NotesLedgerRepository ledgerRepository;
    private final TableNoteRepository noteRepository;
    private final OriginalFiles originalFiles;
    private final TransactionTemplate transactionTemplate;

    /**
     * 지우고 다시 색인한다.
     *
     * @param documentId 문서
     * @return AI 서버 응답(청크 수, 못 넣은 대장 줄 수)
     * @throws CustomException 원본이 없으면 ORIGINAL_FILE_MISSING, AI 서버 실패는 그 ErrorCode
     */
    FastApiUploadResponse reindex(Long documentId) {
        Upload upload = transactionTemplate.execute(status -> uploadOf(documentId));
        fastApiClient.deleteDocument(documentId);
        return fastApiClient.uploadDocument(new FileSystemResource(upload.file()), upload.filename(), documentId,
                upload.metadata());
    }

    /**
     * 색인 메타데이터(묶음 값, 학년도)를 지금 DB 값으로 고친다.
     *
     * @param documentId   문서
     * @param groupKey     참이면 묶음 값을 보낸다
     * @param academicYear 참이면 학년도를 보내고 표 소개 글을 다시 만든다
     * @throws CustomException AI 서버 실패는 그 ErrorCode, 표 소개 글을 못 만들면 FASTAPI_QUERY_FAILED
     */
    void patch(Long documentId, boolean groupKey, boolean academicYear) {
        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new CustomException(ErrorCode.DOCUMENT_NOT_FOUND));
        MetadataPatch patch = MetadataPatch.empty();
        if (groupKey) {
            patch = patch.withGroupKey(document.getGroupKey());
        }
        if (academicYear) {
            patch = patch.withAcademicYear(document.getAcademicYear());
        }
        if (patch.isEmpty()) {
            return;
        }
        fastApiClient.patchMetadata(documentId, patch);
        if (academicYear) {
            FastApiTableCardRebuildResponse rebuilt = fastApiClient.rebuildTableCards(List.of(documentId));
            if (rebuilt.hasFailures()) {
                throw new CustomException(ErrorCode.FASTAPI_QUERY_FAILED, "표 소개 글을 다시 만들지 못했어요.");
            }
        }
    }

    // 다시 색인에 보낼 파일과 메타데이터. 카테고리가 지연 로딩이라 트랜잭션 안에서 만든다
    private Upload uploadOf(Long documentId) {
        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new CustomException(ErrorCode.DOCUMENT_NOT_FOUND));
        Path file = originalFiles.find(document)
                .orElseThrow(() -> new CustomException(ErrorCode.ORIGINAL_FILE_MISSING));
        String ledgerJson = ledgerRepository.findById(documentId)
                .map(ledger -> LedgerSnapshot.read(ledger,
                        noteRepository.findAllByDocumentIdOrderByTableNumberAscSideAscLineOrderAsc(documentId)))
                .map(LedgerSnapshot::toIndexJson).orElse(null);
        DocumentSource source = document.getSource();
        Category category = document.getCategory();
        FastApiDocumentMetadata metadata = new FastApiDocumentMetadata(source.ledgerId(), source.url(),
                source.postedAt(), source.academicYear(), category == null ? null : category.getId(),
                category == null ? null : category.getName(), document.isSearchExcluded(), document.getGroupKey(),
                ledgerJson);
        return new Upload(file, document.getOriginalName(), metadata);
    }

    private record Upload(Path file, String filename, FastApiDocumentMetadata metadata) {
    }
}

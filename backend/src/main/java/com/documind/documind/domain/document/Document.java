package com.documind.documind.domain.document;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.category.Category;
import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 업로드된 문서 메타데이터와 처리 상태를 저장하는 Entity이다.
 */
@Entity
// 매핑할 테이블 이름 지정
@Table(name = "documents")
// 모든 필드의 getter 메서드 자동 생성 (Lombok)
@Getter
// 기본 생성자 자동 생성, PROTECTED로 설정해 외부에서 직접 new Document() 못하게 막음
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Document {

    private static final int MAX_STORED_FILE_PATH_LENGTH = 500;

    // PK 지정
    @Id
    // AUTO_INCREMENT (DB가 값을 자동 증가시킴)
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // users 테이블과의 N:1 관계. LAZY: 실제 접근 시점에만 SELECT 쿼리 실행
    @ManyToOne(fetch = FetchType.LAZY)
    // FK 컬럼명 지정. nullable=false: 문서는 반드시 업로드한 사용자가 존재해야 함
    @JoinColumn(name = "uploaded_by", nullable = false)
    private User uploadedBy;

    // categories 테이블과의 N:1 관계. LAZY: 실제 접근 시점에만 SELECT 쿼리 실행
    @ManyToOne(fetch = FetchType.LAZY)
    // FK 컬럼명 지정. nullable=true: 카테고리 미분류 문서 허용
    @JoinColumn(name = "category_id", nullable = true)
    private Category category;

    // 서버 저장 파일명 (UUID 등으로 생성). NOT NULL, 최대 길이 255
    @Column(nullable = false, length = 255)
    private String fileName;

    // 업로드된 원본 파일명. NOT NULL, 최대 길이 255
    @Column(nullable = false, length = 255)
    private String originalName;

    // 파일 크기 (bytes 단위). NOT NULL
    @Column(nullable = false)
    private Long fileSize;

    // 파일 형식 (예: application/pdf). NOT NULL, 최대 길이 100
    @Column(nullable = false, length = 100)
    private String mimeType;

    // ChromaDB에 저장된 청크 수. 벡터 임베딩 완료 여부 확인에 사용. 기본값 0
    @Column(nullable = false)
    private Integer chunkCount = 0;

    // 업로드 요청에서 FastAPI 청킹·임베딩·ChromaDB 저장 완료까지 걸린 시간(ms). 처리 전에는 null
    @Column
    private Long processingDurationMs;

    // 문서 색인 처리 상태. 기존 데이터는 null일 수 있으므로 응답 변환 시 READY로 보정한다.
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private DocumentProcessingStatus processingStatus;

    // 논리삭제 플래그. 물리삭제 대신 is_active=false로 비활성화해 FK 무결성 보존
    @Column(nullable = false)
    private Boolean isActive = true;

    // 처리 실패 이유. 관리자 화면에 그대로 보여도 되는 문장만 담는다(내부 오류 글은 넣지 않는다). 성공하면 null
    @Column(length = 500)
    private String processingError;

    // 문서 대장 ID(예: www/bbs/11/110588/a162900). 화면에서 직접 올린 문서는 null
    @Column(length = 200)
    private String sourceLedgerId;

    // 원래 주소(학교 누리집). 답변 출처 링크에 쓴다
    @Column(length = 1000)
    private String sourceUrl;

    // 원래 게시일
    @Column
    private LocalDate sourcePostedAt;

    // 학년도. M2 검색 범위 좁히기에 쓴다
    @Column
    private Integer academicYear;

    // 파일 내용의 SHA-256(16진수 64자). 같은 파일 다시 올리기를 막는다
    @Column(length = 64)
    private String contentSha256;

    // 게시된 곳(ADR-0051 결정 2). 답 화면의 '참고한 문서'를 만든다. 대장 값 그대로이고 화면 문구는 답 변환이 만든다
    @Column(length = 50)
    private String originSite;

    @Column(length = 100)
    private String originSiteName;

    @Column(length = 100)
    private String originBoard;

    @Column(length = 500)
    private String originTitle;

    // 첨부 파일이면 그 게시글(참고한 문서는 게시글로 연결한다). 게시글이 대장에 없으면 null
    @Column(length = 500)
    private String originParentTitle;

    @Column(length = 1000)
    private String originParentUrl;

    // 같은 종류 문서를 묶는 값(#299). 같은 묶음의 다른 학년도 문서가 표의 다른 해 판이다. 없으면 null
    @Column(length = 200)
    private String groupKey;

    // 검색 제외 문서(#299): 표 조회만 되고 답의 근거로 검색되지 않는다
    @Column(nullable = false)
    private boolean searchExcluded;

    // 관리자 검토 상태(#345). 검토를 거치지 않은 문서는 null
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private DocumentReviewStatus reviewStatus;

    // 원본 파일 보관 위치(보관 폴더 기준 상대 경로 {documentId}/{fileName}). 서버에 원본이 없으면 null
    @Column(length = 500)
    private String storedFilePath;

    // 한 묶음 한 학년도의 대표 문서(해 탭에 쓸 문서). DB 생성 칸 유일 색인 uk_documents_year_primary_slot이 받친다
    @Column(nullable = false)
    private boolean yearPrimary;

    // 마지막 색인에서 원문에서 찾지 못한 주석 대장 줄 수. 대장 없이 색인했으면 null
    @Column
    private Integer notesLedgerMissing;

    // 문서 자동 요약 결과. 고도화 단계에서 사용하므로 현재는 NULL 유지
    @Column(columnDefinition = "TEXT")
    private String summary;

    // NOT NULL, updatable=false: 최초 저장 후 변경 불가
    // columnDefinition="datetime(6)": 마이크로초 정밀도 지정.
    // 미지정 시 H2(MODE=MySQL)가 DATETIME을 초 단위로만 저장해 createdAt 정렬 테스트가 불안정해진다.
    @Column(nullable = false, updatable = false, columnDefinition = "datetime(6)")
    private LocalDateTime createdAt;

    /**
     * DB에 INSERT 되기 직전 생성 시각을 기록한다.
     */
    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now();
    }

    /**
     * 업로드 문서 Entity를 생성한다.
     *
     * @param uploadedBy   문서를 업로드한 관리자
     * @param category     문서 카테고리. 미분류면 null
     * @param fileName     서버에 저장할 파일명
     * @param originalName 사용자가 업로드한 원본 파일명
     * @param fileSize     파일 크기(bytes)
     * @param mimeType     파일 MIME 타입
     * @return 초기 처리 상태의 문서 Entity
     */
    public static Document create(User uploadedBy, Category category,
                                  String fileName, String originalName,
                                  Long fileSize, String mimeType) {
        return create(uploadedBy, category, fileName, originalName, fileSize, mimeType, DocumentSource.EMPTY, null);
    }

    /**
     * 출처 정보와 파일 지문을 함께 가진 업로드 문서 Entity를 생성한다.
     *
     * @param uploadedBy    문서를 업로드한 관리자
     * @param category      문서 카테고리. 미분류면 null
     * @param fileName      서버에 저장할 파일명
     * @param originalName  사용자가 업로드한 원본 파일명
     * @param fileSize      파일 크기(bytes)
     * @param mimeType      파일 MIME 타입
     * @param source        문서 대장 정보(대장 ID·원래 주소·게시일·학년도). 없으면 {@link DocumentSource#EMPTY}
     * @param contentSha256 파일 내용 SHA-256. 모르면 null
     * @return 초기 처리 상태의 문서 Entity
     */
    public static Document create(User uploadedBy, Category category,
                                  String fileName, String originalName,
                                  Long fileSize, String mimeType,
                                  DocumentSource source, String contentSha256) {
        Document doc = new Document();
        doc.uploadedBy = uploadedBy;
        doc.category = category;
        doc.fileName = fileName;
        doc.originalName = originalName;
        doc.fileSize = fileSize;
        doc.mimeType = mimeType;
        doc.chunkCount = 0;
        doc.processingStatus = DocumentProcessingStatus.PROCESSING;
        doc.isActive = true;
        doc.sourceLedgerId = source.ledgerId();
        doc.sourceUrl = source.url();
        doc.sourcePostedAt = source.postedAt();
        doc.academicYear = source.academicYear();
        doc.contentSha256 = contentSha256;
        return doc;
    }

    /**
     * 문서 대장 정보를 값 객체로 돌려준다.
     *
     * @return 대장 ID·원래 주소·게시일·학년도
     */
    public DocumentSource getSource() {
        return new DocumentSource(sourceLedgerId, sourceUrl, sourcePostedAt, academicYear);
    }

    /**
     * 게시 정보(사이트·게시판·제목·첨부의 게시글)를 값 객체로 돌려준다.
     *
     * @return 게시 정보. 없으면 모든 칸이 null
     */
    public DocumentOrigin getOrigin() {
        return new DocumentOrigin(originSite, originSiteName, originBoard, originTitle, originParentTitle, originParentUrl);
    }

    /**
     * 게시 정보를 바꾼다. 업로드 때와, 이미 올린 문서를 대장으로 채울 때 쓴다.
     *
     * @param origin 게시 정보. 없으면 {@link DocumentOrigin#EMPTY}
     */
    public void applyOrigin(DocumentOrigin origin) {
        this.originSite = origin.site();
        this.originSiteName = origin.siteName();
        this.originBoard = origin.board();
        this.originTitle = origin.title();
        this.originParentTitle = origin.parentTitle();
        this.originParentUrl = origin.parentUrl();
    }

    /**
     * 판 정보(묶음 값, 검색 제외)를 넣는다. 검색 제외는 색인할 때 정해지므로 올릴 때만 부른다.
     *
     * @param edition 판 정보. 없으면 {@link DocumentEdition#EMPTY}
     */
    public void applyEdition(DocumentEdition edition) {
        this.groupKey = edition.groupKey();
        this.searchExcluded = edition.searchExcluded();
    }

    /**
     * 묶음 값을 바꾼다. 값이 바뀌면 대표 표시가 꺼진다(다른 묶음의 대표가 될 수 없다).
     *
     * @param groupKey 묶음 값. null이나 빈 글이면 묶음에서 뺀다
     */
    public void changeGroupKey(String groupKey) {
        String changed = new DocumentEdition(groupKey, searchExcluded).groupKey();
        if (!Objects.equals(this.groupKey, changed)) {
            this.yearPrimary = false;
        }
        this.groupKey = changed;
    }

    /**
     * 학년도를 바꾼다. 값이 바뀌면 대표 표시가 꺼진다(다른 해의 대표가 될 수 없다).
     *
     * @param academicYear 학년도. null이면 비운다
     * @throws CustomException 학년도 범위를 벗어나면 INVALID_DOCUMENT_SOURCE
     */
    public void changeAcademicYear(Integer academicYear) {
        Integer changed = new DocumentSource(null, null, null, academicYear).academicYear();
        if (!Objects.equals(this.academicYear, changed)) {
            this.yearPrimary = false;
        }
        this.academicYear = changed;
    }

    /**
     * 이 문서를 그 묶음, 그 학년도의 대표 문서로 표시한다. 같은 해의 다른 대표를 끄는 일은 부르는 쪽이 한다.
     *
     * @throws CustomException 묶음이나 학년도가 없으면 GROUP_CHANGE_INVALID
     */
    public void choosePrimary() {
        if (groupKey == null || academicYear == null) {
            throw new CustomException(ErrorCode.GROUP_CHANGE_INVALID, "묶음과 학년도가 있는 문서만 대표 문서로 고를 수 있어요.");
        }
        this.yearPrimary = true;
    }

    /**
     * 대표 표시를 끈다.
     */
    public void clearPrimary() {
        this.yearPrimary = false;
    }

    /**
     * 검색 제외 여부를 바꾼다. 색인을 다시 만드는 반영에서만 부른다.
     *
     * @param searchExcluded 참이면 표 조회만 되고 검색에 안 나온다
     */
    public void changeSearchExcluded(boolean searchExcluded) {
        this.searchExcluded = searchExcluded;
    }

    /**
     * 검토 대기로 둔다(화면 업로드, 승인 반영 되돌리기). 검색 제외가 되고, 묶음 값을 비워 해 탭에 끼지 않게 한다.
     * 학년도는 그대로 둔다.
     */
    public void markPendingReview() {
        this.reviewStatus = DocumentReviewStatus.PENDING;
        this.searchExcluded = true;
        this.groupKey = null;
        this.yearPrimary = false;
    }

    /**
     * 승인 반영이 성공했을 때 승인됨으로 둔다. 검토 대기 문서와 검토를 거치지 않은 문서(null)만 된다.
     *
     * @throws CustomException 승인 안 함 문서면 REVIEW_NOT_DECIDED(검토를 다시 열어야 함)
     */
    public void approveReview() {
        if (reviewStatus == DocumentReviewStatus.REJECTED) {
            throw new CustomException(ErrorCode.REVIEW_NOT_DECIDED, "승인 안 함 문서는 검토를 다시 연 뒤 승인할 수 있어요.");
        }
        this.reviewStatus = DocumentReviewStatus.APPROVED;
    }

    /**
     * 검토 대기 문서를 승인 안 함으로 둔다. 검색 제외로 남는다.
     *
     * @throws CustomException 검토 대기가 아니면 REVIEW_INVALID
     */
    public void rejectReview() {
        requireReviewStatus(DocumentReviewStatus.PENDING);
        this.reviewStatus = DocumentReviewStatus.REJECTED;
        this.searchExcluded = true;
    }

    /**
     * 승인 안 함 문서의 검토를 다시 연다(검토 대기).
     *
     * @throws CustomException 승인 안 함이 아니면 REVIEW_INVALID
     */
    public void reopenReview() {
        requireReviewStatus(DocumentReviewStatus.REJECTED);
        this.reviewStatus = DocumentReviewStatus.PENDING;
    }

    /**
     * 원본 파일 보관 위치를 기록한다.
     *
     * @param storedFilePath 보관 폴더 기준 상대 경로. 앞뒤 공백은 뺀다
     * @throws IllegalArgumentException 빈 글이거나 500자를 넘으면
     */
    public void storeOriginal(String storedFilePath) {
        String path = storedFilePath == null ? "" : storedFilePath.trim();
        if (path.isEmpty() || path.length() > MAX_STORED_FILE_PATH_LENGTH) {
            throw new IllegalArgumentException("원본 위치는 1~" + MAX_STORED_FILE_PATH_LENGTH + "자여야 합니다.");
        }
        this.storedFilePath = path;
    }

    /**
     * 서버에 원본 파일이 있는지.
     *
     * @return 원본 위치가 기록되어 있으면 참
     */
    public boolean hasStoredFile() {
        return storedFilePath != null;
    }

    /**
     * 마지막 색인에서 원문에서 찾지 못한 주석 대장 줄 수를 기록한다.
     *
     * @param notesLedgerMissing AI 서버 응답의 notes_ledger_missing. 대장 없이 색인했으면 null
     */
    public void recordNotesLedgerMissing(Integer notesLedgerMissing) {
        this.notesLedgerMissing = notesLedgerMissing;
    }

    private void requireReviewStatus(DocumentReviewStatus expected) {
        if (reviewStatus != expected) {
            throw new CustomException(ErrorCode.REVIEW_INVALID, "검토 상태가 " + expected + "인 문서만 할 수 있어요.");
        }
    }

    /**
     * FastAPI 처리 완료 후 청크 수와 처리 시간을 업데이트한다.
     *
     * @param chunkCount           ChromaDB에 저장된 청크 수
     * @param processingDurationMs 업로드 처리에 걸린 시간(ms)
     */
    public void completeProcessing(int chunkCount, long processingDurationMs) {
        this.chunkCount = chunkCount;
        this.processingDurationMs = processingDurationMs;
        this.processingStatus = DocumentProcessingStatus.READY;
        this.processingError = null;
    }

    /**
     * FastAPI 처리 실패 상태와 이유를 기록한다.
     *
     * @param processingDurationMs 실패까지 걸린 시간(ms)
     * @param reason               관리자 화면에 보여도 되는 실패 이유. 500자를 넘으면 자른다
     */
    public void failProcessing(long processingDurationMs, String reason) {
        this.processingDurationMs = processingDurationMs;
        this.processingStatus = DocumentProcessingStatus.FAILED;
        this.processingError = reason == null || reason.length() <= 500 ? reason : reason.substring(0, 500);
    }

    /**
     * 문서를 논리 삭제한다. is_active=false로 설정해 FK 무결성을 보존하면서 비활성화한다.
     * 채팅 메시지의 출처(sources) JSON이 document_id를 참조하므로 물리 삭제를 사용하지 않는다.
     */
    public void deactivate() {
        this.isActive = false;
    }
}

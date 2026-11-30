package com.documind.documind.domain.document;

import com.documind.documind.domain.auth.User;
import com.documind.documind.domain.category.Category;
import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDate;
import java.time.LocalDateTime;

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
     * 묶음 값을 바꾼다. 이미 올린 문서를 대장으로 채울 때 쓴다.
     *
     * @param groupKey 묶음 값. null이면 묶음에서 뺀다
     */
    public void changeGroupKey(String groupKey) {
        this.groupKey = new DocumentEdition(groupKey, searchExcluded).groupKey();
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

package com.documind.documind.domain.document;

import com.documind.documind.global.exception.CustomException;
import com.documind.documind.global.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * 관리자가 올린 원본 파일을 보관 폴더에 둔다(#349). 다시 색인할 때 이 파일을 쓴다.
 *
 * <p>위치는 보관 폴더 기준 상대 경로 {@code {documentId}/{fileName}}이고 {@code documents.stored_file_path}에 기록한다.
 * {@code fileName}은 서버가 만든 이름(UUID + 확장자)이라 사용자가 준 이름이 경로에 들어가지 않는다.
 * 문서를 논리 삭제해도 원본은 남긴다.</p>
 */
@Component
@Slf4j
public class DocumentFileStorage {

    private final Path root;

    /**
     * @param storageDir 보관 폴더. 환경값 {@code DOCUMENT_STORAGE_DIR}(운영 컨테이너는 볼륨 {@code /data/documents})
     */
    public DocumentFileStorage(@Value("${document.storage.dir}") String storageDir) {
        this.root = Path.of(storageDir).toAbsolutePath().normalize();
    }

    /**
     * 보관 폴더 절대 경로.
     *
     * @return 보관 폴더
     */
    public Path root() {
        return root;
    }

    /**
     * 원본 파일을 {@code {documentId}/{fileName}}에 저장한다. 같은 자리에 파일이 있으면 덮어쓴다.
     *
     * @param documentId 문서 PK
     * @param fileName   서버가 만든 저장 파일명(경로 구분자 없음)
     * @param file       올린 파일
     * @return 보관 폴더 기준 상대 경로
     * @throws CustomException 파일을 쓰지 못하면 FILE_READ_FAILED
     */
    public String store(Long documentId, String fileName, MultipartFile file) {
        String relativePath = relativePath(documentId, fileName);
        Path target = resolve(relativePath);
        try {
            Files.createDirectories(target.getParent());
            try (InputStream inputStream = file.getInputStream()) {
                Files.copy(inputStream, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.warn("원본 파일 저장 실패. documentId={} path={}", documentId, target, e);
            throw new CustomException(ErrorCode.FILE_READ_FAILED);
        }
        return relativePath;
    }

    /**
     * 상대 경로를 보관 폴더 안의 절대 경로로 바꾼다.
     *
     * @param relativePath {@code documents.stored_file_path} 값
     * @return 절대 경로
     * @throws IllegalArgumentException 보관 폴더 밖을 가리키면
     */
    public Path resolve(String relativePath) {
        Path resolved = root.resolve(relativePath).normalize();
        if (!resolved.startsWith(root) || resolved.equals(root)) {
            throw new IllegalArgumentException("원본 위치가 보관 폴더 밖을 가리킵니다: " + relativePath);
        }
        return resolved;
    }

    /**
     * 문서의 원본 폴더를 지운다. 문서 저장이 롤백되어 원본만 남았을 때 정리용으로 쓴다(논리 삭제에는 쓰지 않음).
     *
     * @param documentId 문서 PK
     */
    public void deleteDocumentFiles(Long documentId) {
        Path directory = root.resolve(String.valueOf(documentId)).normalize();
        try {
            FileSystemUtils.deleteRecursively(directory);
        } catch (IOException e) {
            // 정리 실패가 사용자 응답을 덮어쓰지 않게 기록만 한다
            log.warn("롤백된 문서의 원본 폴더 정리 실패. documentId={} path={}", documentId, directory, e);
        }
    }

    // {documentId}/{fileName}. 저장 파일명에 경로 구분자나 상위 폴더가 섞이면 거절한다
    private static String relativePath(Long documentId, String fileName) {
        if (documentId == null || fileName == null || fileName.isBlank()
                || fileName.contains("/") || fileName.contains("\\") || fileName.equals("..")) {
            throw new IllegalArgumentException("원본 저장 위치를 만들 수 없습니다: " + documentId + "/" + fileName);
        }
        return documentId + "/" + fileName;
    }
}

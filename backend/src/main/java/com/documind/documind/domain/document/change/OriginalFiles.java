package com.documind.documind.domain.document.change;

import com.documind.documind.domain.document.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 보관한 원본 파일의 위치(#350). 다시 색인은 이 파일을 AI 서버에 다시 올린다.
 *
 * <p>보관 폴더는 설정 {@code document.storage.dir}(환경값 {@code DOCUMENT_STORAGE_DIR})이고, 문서의
 * {@code stored_file_path}는 그 폴더 기준 상대 경로다.</p>
 */
@Component
public class OriginalFiles {

    private final Path root;

    /**
     * @param root 보관 폴더
     */
    public OriginalFiles(@Value("${document.storage.dir:/data/documents}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    /**
     * 문서의 원본 파일을 찾는다. 보관 폴더 밖을 가리키는 위치는 없는 것으로 본다.
     *
     * @param document 문서
     * @return 읽을 수 있는 원본 파일. 위치가 없거나 파일이 없으면 비어 있다
     */
    public Optional<Path> find(Document document) {
        if (!document.hasStoredFile()) {
            return Optional.empty();
        }
        Path file = root.resolve(document.getStoredFilePath()).normalize();
        return file.startsWith(root) && Files.isReadable(file) ? Optional.of(file) : Optional.empty();
    }
}

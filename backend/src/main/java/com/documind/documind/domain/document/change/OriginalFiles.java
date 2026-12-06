package com.documind.documind.domain.document.change;

import com.documind.documind.domain.document.Document;
import com.documind.documind.domain.document.DocumentFileStorage;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 다시 색인에 쓸 원본 파일을 찾는다(#350). 보관 폴더와 경로 규칙은 {@link DocumentFileStorage} 한 곳에 있다.
 */
@Component
@RequiredArgsConstructor
public class OriginalFiles {

    private final DocumentFileStorage storage;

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
        try {
            Path file = storage.resolve(document.getStoredFilePath());
            return Files.isReadable(file) ? Optional.of(file) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}

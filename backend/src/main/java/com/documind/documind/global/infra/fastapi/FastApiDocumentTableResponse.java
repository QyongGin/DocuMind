package com.documind.documind.global.infra.fastapi;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * FastAPI GET /documents/{id}/tables/{number} 응답 DTO(docs/project/챗봇-답변-형식.md §3 'AI 서버가 주는 출처와 표').
 *
 * @param documentId  요청한 문서 번호
 * @param tableNumber 요청한 문서 안 표 번호
 * @param table       표 하나의 전체. 없으면 null
 * @param reason      표가 없는 이유(table_not_found, load_failed). 표가 있으면 null
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FastApiDocumentTableResponse(
        @JsonProperty("document_id") Long documentId,
        @JsonProperty("table_number") Integer tableNumber,
        Table table,
        String reason
) {

    /**
     * 표 하나의 전체. 화면에 쓰는 칸만 받는다.
     *
     * @param title        표가 시작하는 청크의 섹션 경로('1장 &gt; 1절'). 없으면 빈 글
     * @param academicYear 학년도. 모르면 null
     * @param shape        줄 모양. raw(마크다운 표 줄) 또는 odl('가 | 나' 줄)
     * @param header       머리글 줄(raw는 구분 줄 포함)
     * @param lines        표 전체 줄(머리글 포함)
     * @param notes        표 아래 주석 줄
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Table(
            String title,
            @JsonProperty("academic_year") Integer academicYear,
            String shape,
            List<String> header,
            List<String> lines,
            List<String> notes
    ) {
    }
}

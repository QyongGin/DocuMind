package com.documind.documind.domain.document.group;

import java.util.List;

/**
 * 묶음 작업 요청(#366, 6-3절 12, 13번). {@code type}마다 쓰는 칸이 다르다.
 *
 * <table>
 *   <caption>type마다 쓰는 칸</caption>
 *   <tr><th>type</th><th>칸</th></tr>
 *   <tr><td>MOVE</td><td>documentIds, toGroupKey(null이면 묶음에서 뺌)</td></tr>
 *   <tr><td>MERGE</td><td>fromGroupKeys, toGroupKey</td></tr>
 *   <tr><td>SPLIT</td><td>groupKey, documentIds, newGroupKey(이미 있는 이름이면 400)</td></tr>
 *   <tr><td>PRIMARY</td><td>groupKey, academicYear, documentId(null이면 대표를 풂)</td></tr>
 *   <tr><td>YEAR</td><td>documentId, academicYear(null이면 비움)</td></tr>
 * </table>
 *
 * @param type          작업 종류
 * @param documentIds   옮기거나 나눌 문서
 * @param toGroupKey    옮기거나 합칠 묶음
 * @param fromGroupKeys 합칠 묶음들
 * @param groupKey      나누거나 대표를 고를 묶음
 * @param newGroupKey   나눠 만들 새 묶음
 * @param academicYear  대표를 고를 해, 고칠 학년도
 * @param documentId    대표 문서, 학년도를 고칠 문서
 */
public record GroupChangeRequest(String type, List<Long> documentIds, String toGroupKey, List<String> fromGroupKeys,
                                 String groupKey, String newGroupKey, Integer academicYear, Long documentId) {
}

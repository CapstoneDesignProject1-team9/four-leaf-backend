package com.fourleaf.backend.dto;

public record SourceDocumentResponse(
        String content,
        String source,
        String category,
        // 공지 제목 또는 강의계획서 과목명. AI 서버가 보내지 않으면 null.
        String title
) {
}

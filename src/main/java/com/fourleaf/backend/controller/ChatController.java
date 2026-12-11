package com.fourleaf.backend.controller;

import com.fourleaf.backend.dto.ChatRequest;
import com.fourleaf.backend.dto.ChatResponse;
import com.fourleaf.backend.service.AiService;
import java.nio.charset.StandardCharsets;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/v1/chat")
@CrossOrigin(origins = "*") // 개발 환경에서 프론트엔드 직접 호출 허용
public class ChatController {

    private static final MediaType NDJSON =
            new MediaType("application", "x-ndjson", StandardCharsets.UTF_8);

    private final AiService aiService;

    public ChatController(AiService aiService) {
        this.aiService = aiService;
    }

    /**
     * AI 튜터 채팅 질의응답 API
     * 
     * @param request 사용자 질문 (message, sessionId)
     * @return AI 답변 및 참고 문서 (answer, sources, sessionId)
     */
    @PostMapping
    public ResponseEntity<ChatResponse> chat(@RequestBody ChatRequest request) {
        // 메시지 유효성 검사 (빈 메시지 방지)
        if (request == null || request.message() == null || request.message().trim().isEmpty()) {
            return ResponseEntity.badRequest().body(
                    new ChatResponse("질문 메시지를 입력해주세요.")
            );
        }

        ChatResponse response = aiService.chat(request);
        return ResponseEntity.ok(response);
    }

    /**
     * AI 튜터 답변을 생성되는 대로 흘려보내는 API (NDJSON, 한 줄에 이벤트 하나)
     * <ul>
     *   <li>{"type":"delta","text":...}: 답변 조각</li>
     *   <li>{"type":"done", answer, sources, session_id, options}: 마지막 이벤트, answer가 최종 답변</li>
     *   <li>{"type":"error","detail":...}: 실패 안내</li>
     * </ul>
     *
     * @param request 사용자 질문 (message, sessionId)
     * @return NDJSON 스트림
     */
    @PostMapping(value = "/stream", produces = "application/x-ndjson")
    public ResponseEntity<StreamingResponseBody> chatStream(@RequestBody ChatRequest request) {
        if (request == null || request.message() == null || request.message().trim().isEmpty()) {
            byte[] error = AiService.errorEvent("질문 메시지를 입력해주세요.").getBytes(StandardCharsets.UTF_8);
            return ResponseEntity.badRequest().contentType(NDJSON).body(out -> out.write(error));
        }
        return ResponseEntity.ok()
                .contentType(NDJSON)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                // nginx가 모아 두지 않고 바로 브라우저로 보내게 한다.
                .header("X-Accel-Buffering", "no")
                .body(out -> aiService.streamChat(request, out));
    }
}

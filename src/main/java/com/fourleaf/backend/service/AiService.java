package com.fourleaf.backend.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fourleaf.backend.dto.AdvisorAskRequest;
import com.fourleaf.backend.dto.AdvisorAskResponse;
import com.fourleaf.backend.dto.ChatRequest;
import com.fourleaf.backend.dto.ChatResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Service
public class AiService {

    private static final Logger log = LoggerFactory.getLogger(AiService.class);
    static final String MODEL_WARMING_UP_MESSAGE = "AI 모델을 준비하고 있어요. 1~2분 후 다시 질문해 주세요.";
    static final String AI_UNAVAILABLE_MESSAGE = "현재 AI 서비스 점검 중이거나 일시적인 장애가 발생했습니다. 잠시 후 다시 시도해주세요.";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final RestClient aiRestClient;

    public AiService(RestClient aiRestClient) {
        this.aiRestClient = aiRestClient;
    }

    /**
     * AI 서버(FastAPI)로 사용자의 질문을 전달하고 답변을 받아옵니다.
     * 
     * @param request 사용자 질문 DTO
     * @return AI 튜터 응답 DTO
     */
    public ChatResponse chat(ChatRequest request) {
        // 학생 질문 원문은 AI 서버의 chat_logs(보관 기한 있음)에만 남기고 애플리케이션 로그에는 남기지 않는다.
        log.info("AI 채팅 요청 전송: length={}, sessionId='{}'", request.message().length(), request.sessionId());

        try {
            ChatResponse response = aiRestClient.post()
                    .uri("/api/v1/tutor/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(tutorRequestBody(request))
                    .retrieve()
                    .body(ChatResponse.class);

            if (response == null) {
                log.warn("AI 서비스로부터 빈 응답을 받았습니다.");
                return new ChatResponse("AI 응답을 불러오지 못했습니다. 잠시 후 다시 시도해주세요.");
            }

            return response;

        } catch (HttpServerErrorException.ServiceUnavailable e) {
            // LLM 서버(Modal)가 꺼져 있다가 켜지는 중. 첫 요청이 서버를 깨우므로 잠시 후 다시 물으면 된다.
            log.warn("AI 모델 준비 중: {}", e.getMessage());
            return new ChatResponse(MODEL_WARMING_UP_MESSAGE);
        } catch (RestClientException e) {
            log.error("AI 서비스 호출 실패: {}", e.getMessage(), e);
            return new ChatResponse(AI_UNAVAILABLE_MESSAGE);
        }
    }

    /**
     * AI 서버의 답변 스트림(NDJSON: delta/done/error 이벤트)을 받는 대로 그대로 흘려보냅니다.
     * AI 서버가 오류 상태 코드를 돌려주면 같은 형식의 error 이벤트 한 줄로 바꿔 보냅니다.
     *
     * @param request 사용자 질문 DTO
     * @param out     브라우저로 보낼 응답 스트림
     */
    public void streamChat(ChatRequest request, OutputStream out) {
        log.info("AI 채팅 스트림 요청 전송: length={}, sessionId='{}'", request.message().length(), request.sessionId());
        try {
            aiRestClient.post()
                    .uri("/api/v1/tutor/chat/stream")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(tutorRequestBody(request))
                    .exchange((req, res) -> {
                        if (res.getStatusCode().value() == 503) {
                            log.warn("AI 모델 준비 중(스트림)");
                            writeError(out, MODEL_WARMING_UP_MESSAGE);
                        } else if (res.getStatusCode().isError()) {
                            log.error("AI 스트림 호출 실패: HTTP {}", res.getStatusCode().value());
                            writeError(out, AI_UNAVAILABLE_MESSAGE);
                        } else {
                            relay(res.getBody(), out);
                        }
                        return null;
                    });
        } catch (RestClientException e) {
            log.error("AI 스트림 호출 실패: {}", e.getMessage(), e);
            writeError(out, AI_UNAVAILABLE_MESSAGE);
        }
    }

    private static Map<String, Object> tutorRequestBody(ChatRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", request.message());
        if (request.sessionId() != null && !request.sessionId().isBlank()) {
            body.put("session_id", request.sessionId());
        }
        if (request.courseName() != null && !request.courseName().isBlank()) {
            body.put("course_name", request.courseName());
        }
        return body;
    }

    /** 받은 만큼 바로 보낸다(flush). 모아 두면 스트리밍 효과가 사라진다. */
    private static void relay(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[4096];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            out.flush();
        }
    }

    /** 스트림 error 이벤트 한 줄(NDJSON). */
    public static String errorEvent(String detail) {
        try {
            return JSON.writeValueAsString(Map.of("type", "error", "detail", detail)) + "\n";
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void writeError(OutputStream out, String detail) {
        try {
            out.write(errorEvent(detail).getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException e) {
            // 브라우저가 이미 연결을 끊었으면 보낼 곳이 없다.
            log.debug("오류 이벤트 전송 실패: {}", e.getMessage());
        }
    }

    /**
     * AI 서버(FastAPI)로 교수자 질문을 전달하고, 학생 질문 기록을 분석한 답변을 받아옵니다.
     *
     * @param request 교수자 질문과 (선택) 분석 기간
     * @return 답변과 집계. AI 서비스 호출에 실패하면 null
     */
    public AdvisorAskResponse askAdvisor(AdvisorAskRequest request) {
        // 교수자 질문에도 학생 이름 등이 들어갈 수 있어 원문 대신 길이만 남긴다.
        log.info("AI 어드바이저 질문 전송: length={}, days={}", request.question().length(), request.days());

        try {
            Map<String, Object> aiRequestBody = new LinkedHashMap<>();
            aiRequestBody.put("question", request.question());
            if (request.days() != null) {
                aiRequestBody.put("days", request.days());
            }

            AdvisorAskResponse response = aiRestClient.post()
                    .uri("/api/v1/advisor/ask")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(aiRequestBody)
                    .retrieve()
                    .body(AdvisorAskResponse.class);

            if (response == null) {
                log.warn("AI 어드바이저 서비스로부터 빈 응답을 받았습니다.");
            }
            return response;

        } catch (RestClientException e) {
            log.error("AI 어드바이저 서비스 호출 실패: {}", e.getMessage(), e);
            return null;
        }
    }
}

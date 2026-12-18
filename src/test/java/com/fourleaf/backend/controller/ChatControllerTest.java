package com.fourleaf.backend.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fourleaf.backend.dto.ChatRequest;
import com.fourleaf.backend.dto.ChatResponse;
import com.fourleaf.backend.service.AiService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ChatController.class)
class ChatControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private AiService aiService;

    @Test
    @DisplayName("정상 질문 시 200 OK와 AI 답변을 반환한다")
    void chat_success() throws Exception {
        // given (가짜 응답 데이터 준비)
        ChatRequest request = new ChatRequest("수강신청 기간이 언제야?");
        ChatResponse expectedResponse = new ChatResponse("수강신청 기간은 2월 10일부터 2월 14일까지입니다.");

        given(aiService.chat(any(ChatRequest.class))).willReturn(expectedResponse);

        // when & then (요청 전송 및 검증)
        mockMvc.perform(post("/api/v1/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("수강신청 기간은 2월 10일부터 2월 14일까지입니다."));
    }

    @Test
    @DisplayName("과목명이 포함된 정상 질문 시 200 OK와 AI 답변을 반환한다")
    void chat_withCourseName_success() throws Exception {
        // given
        ChatRequest request = new ChatRequest("중간고사 일정 알려줘", "session-123", "컴퓨터구조");
        ChatResponse expectedResponse = new ChatResponse("중간고사는 4월 20일입니다.");

        given(aiService.chat(any(ChatRequest.class))).willReturn(expectedResponse);

        // when & then
        mockMvc.perform(post("/api/v1/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("중간고사는 4월 20일입니다."));
    }

    @Test
    @DisplayName("빈 질문을 보내면 400 Bad Request를 반환한다")
    void chat_emptyMessage_badRequest() throws Exception {
        // given (빈 메시지)
        ChatRequest emptyRequest = new ChatRequest("   ");

        // when & then
        mockMvc.perform(post("/api/v1/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(emptyRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.answer").value("질문 메시지를 입력해주세요."));
    }

    @Test
    @DisplayName("스트림 API는 AI 서비스가 쓴 이벤트를 NDJSON으로 흘려보낸다")
    void chatStream_success() throws Exception {
        String done = "{\"type\":\"done\",\"answer\":\"답\"}\n";
        willAnswer(invocation -> {
            OutputStream out = invocation.getArgument(1);
            out.write(done.getBytes(StandardCharsets.UTF_8));
            return null;
        }).given(aiService).streamChat(any(ChatRequest.class), any(OutputStream.class));

        MvcResult started = mockMvc.perform(post("/api/v1/chat/stream")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ChatRequest("질문", "s1"))))
                .andExpect(request().asyncStarted())
                .andReturn();

        mockMvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Accel-Buffering", "no"))
                .andExpect(content().string(done));
    }

    @Test
    @DisplayName("스트림 API에 빈 질문을 보내면 400과 error 이벤트를 반환한다")
    void chatStream_emptyMessage_badRequest() throws Exception {
        MvcResult started = mockMvc.perform(post("/api/v1/chat/stream")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ChatRequest(" "))))
                .andReturn();

        mockMvc.perform(asyncDispatch(started))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(AiService.errorEvent("질문 메시지를 입력해주세요.")));
    }

    @Test
    @DisplayName("너무 긴 질문은 AI 서버로 보내지 않고 400과 길이 안내를 반환한다")
    void chat_tooLongMessage_badRequest() throws Exception {
        ChatRequest request = new ChatRequest("가".repeat(ChatController.MAX_MESSAGE_LENGTH + 1));

        mockMvc.perform(post("/api/v1/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.answer").value("질문은 2000자 이내로 입력해주세요."));
        verifyNoInteractions(aiService);
    }
}

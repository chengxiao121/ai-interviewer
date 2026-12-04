package com.xiao.aiagent.controller;

import com.xiao.aiagent.dto.GenerateQuestionsBody;
import com.xiao.aiagent.dto.GenerateQuestionsRequest;
import com.xiao.aiagent.dto.GenerateQuestionsResult;
import com.xiao.aiagent.dto.RagChatRequest;
import com.xiao.aiagent.service.QuestionGenerationService;
import com.xiao.aiagent.service.RagChatService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

/**
 * RAG 能力入口（RAG 回归）：知识库问答 + 从文档生成题目。
 *
 * 与面试入口 /api/assistant/chat 完全分离——RagChat 是独立产品功能（用户拍板），
 * 不碰面试会话状态机、评分、报告；两者只共享底层的向量检索。
 */
@RestController
@RequestMapping("/api/rag")
public class RagController {

    private final RagChatService ragChatService;
    private final QuestionGenerationService questionGenerationService;

    public RagController(RagChatService ragChatService,
                         QuestionGenerationService questionGenerationService) {
        this.ragChatService = ragChatService;
        this.questionGenerationService = questionGenerationService;
    }

    /** 知识库问答（SSE 流式）：body {kbId, message, sessionId} */
    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> chat(@RequestBody RagChatRequest request) {
        return ragChatService.chat(request.kbId(), request.message(), request.sessionId());
    }

    /** 从知识文档生成题目（同步，落 DRAFT）：body {kbId, count, focus} */
    @PostMapping("/generate")
    public GenerateQuestionsResult generate(@RequestBody GenerateQuestionsBody body) {
        if (body == null || body.kbId() == null) {
            throw new IllegalArgumentException("请选择要生成题目的知识库");
        }
        return questionGenerationService.generate(body.kbId(),
                new GenerateQuestionsRequest(body.count(), body.focus()));
    }
}

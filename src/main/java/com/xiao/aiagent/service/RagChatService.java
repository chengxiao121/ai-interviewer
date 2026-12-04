package com.xiao.aiagent.service;

import com.xiao.aiagent.repository.KnowledgeBaseRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;

/**
 * 知识库问答服务（RagChat，RAG 回归）——独立于面试链路的问答入口。
 *
 * 与面试链路的边界（用户拍板"独立功能入口"）：
 *   本服务不碰面试官 / 评分 / 报告 / 会话状态机；sessionId 只用于问答自己的多轮上下文
 *   （复用 ChatMemory Redis 窗口），与 interview_session 的面试会话是两码事，互不干扰。
 *
 * 流程：问题 → 按 kbId 检索片段 → 拼 system（引用约束：只据片段答，不足就说不知道）
 *       → 流式回答 → 收尾写回问答窗口。
 * 反幻觉护栏：prompt 明令只据片段作答，片段不足时明确说"知识库中未找到"，
 *   不编造——这是 RAG 问答与自由闲聊的本质区别。
 */
@Service
public class RagChatService {

    private static final Logger log = LoggerFactory.getLogger(RagChatService.class);

    private static final String SYSTEM_PROMPT = """
            你是知识库问答助手。只依据提供的【知识片段】回答用户问题，不要编造片段之外的内容。
            回答要简洁、有条理，尽量引用片段中的原话作为依据。
            如果片段中没有足够信息回答，明确说"知识库中未找到相关内容"，不要猜测或使用通用知识补全。
            """;

    private static final int TOP_K = 5;
    private static final double THRESHOLD = 0.5;
    private static final int MAX_HISTORY = 20;

    private final ChatModel chatModel;
    private final ChatMemory chatMemory;
    private final DocumentVectorService documentVectorService;
    private final KnowledgeBaseRepository knowledgeBaseRepository;

    public RagChatService(ChatModel chatModel, ChatMemory chatMemory,
                          DocumentVectorService documentVectorService,
                          KnowledgeBaseRepository knowledgeBaseRepository) {
        this.chatModel = chatModel;
        this.chatMemory = chatMemory;
        this.documentVectorService = documentVectorService;
        this.knowledgeBaseRepository = knowledgeBaseRepository;
    }

    /** 流式问答：检索片段 + 窗口历史 → 模型流式输出 → 写回窗口 */
    public Flux<String> chat(Long kbId, String message, String sessionId) {
        if (kbId == null) {
            throw new IllegalArgumentException("请选择要问答的知识库");
        }
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("问题不能为空");
        }
        if (knowledgeBaseRepository.findById(kbId).isEmpty()) {
            throw new IllegalArgumentException("知识库不存在或已删除：id=" + kbId);
        }

        String memoryKey = "rag-" + (sessionId == null || sessionId.isBlank() ? "default" : sessionId);
        List<String> chunks = documentVectorService.searchChunks(kbId, message, TOP_K, THRESHOLD);
        String context = buildContext(chunks);

        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(SYSTEM_PROMPT + "\n\n【知识片段】\n" + context));
        // 窗口历史（问答自己的会话命名空间，与面试窗口隔离）
        List<Message> history = chatMemory.get(memoryKey);
        if (history.size() > MAX_HISTORY) {
            history = history.subList(history.size() - MAX_HISTORY, history.size());
        }
        messages.addAll(history);
        messages.add(new UserMessage(message));

        log.info("RagChat 提问：kbId={}, sessionId={}, 命中 {} 块", kbId, memoryKey, chunks.size());

        StringBuilder answer = new StringBuilder();
        return chatModel.stream(new Prompt(messages))
                .map(chunk -> {
                    String text = chunk.getResult().getOutput().getText();
                    return text == null ? "" : text;
                })
                .filter(text -> !text.isEmpty())
                .doOnNext(answer::append)
                .doOnComplete(() -> {
                    chatMemory.add(memoryKey, new UserMessage(message));
                    chatMemory.add(memoryKey, new AssistantMessage(answer.toString()));
                })
                .doOnError(e -> log.warn("RagChat 流式输出失败：kbId={}, {}", kbId, e.getMessage()));
    }

    /** 知识片段拼装（纯函数，包私有便于单测）：无命中给出明确提示，不让模型裸答 */
    static String buildContext(List<String> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return "（知识库中未检索到相关片段）";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < chunks.size(); i++) {
            sb.append("[").append(i + 1).append("] ").append(chunks.get(i)).append("\n");
        }
        return sb.toString();
    }
}

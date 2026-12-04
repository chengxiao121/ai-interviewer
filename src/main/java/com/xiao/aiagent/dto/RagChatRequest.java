package com.xiao.aiagent.dto;

/**
 * 知识库问答（RagChat）请求。
 *
 * @param kbId    检索哪个知识库（必填）
 * @param message 用户问题
 * @param sessionId 会话 id（用于多轮上下文；为空则由前端生成）
 */
public record RagChatRequest(Long kbId, String message, String sessionId) {
}

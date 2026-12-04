package com.xiao.aiagent.dto;

/**
 * 从知识库文档生成题目的请求（同步）。
 *
 * @param count 生成题数（null/≤0 用默认 10；上限 30，防一次调用过长）
 * @param focus 关注方向（可选，用户填"并发"" JVM"等，作为检索与生成的聚焦提示）
 */
public record GenerateQuestionsRequest(Integer count, String focus) {
}

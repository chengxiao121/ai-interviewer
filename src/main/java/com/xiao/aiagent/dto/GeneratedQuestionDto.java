package com.xiao.aiagent.dto;

/**
 * LLM 从知识文档生成的一道候选题（草稿态，待用户确认启用）。
 * 比 QuestionPreviewDto 多出结构化增强字段——这些正是"教材→题目"生产线
 * 相对"题目清单解析"多出来的价值（难度/关键点/评分标准/追问）。
 */
public record GeneratedQuestionDto(Long id, Integer seq, String category, String stem,
                                   String referenceAnswer, String difficulty,
                                   String keyPoints, String scoringCriteria,
                                   String followUps, String status) {
}

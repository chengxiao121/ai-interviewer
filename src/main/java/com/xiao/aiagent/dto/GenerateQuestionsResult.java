package com.xiao.aiagent.dto;

import java.util.List;

/** 生成题目结果：生成数量 + 草稿列表（前端据此让用户逐条确认/启用） */
public record GenerateQuestionsResult(Long kbId, int generatedCount, List<GeneratedQuestionDto> questions) {
}

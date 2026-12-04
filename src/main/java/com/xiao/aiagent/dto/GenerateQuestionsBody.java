package com.xiao.aiagent.dto;

/** 从文档生成题目的完整请求体（kbId + 生成选项，单层结构便于前端构造） */
public record GenerateQuestionsBody(Long kbId, Integer count, String focus) {
}

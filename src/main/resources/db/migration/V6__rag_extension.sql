-- =====================================================================
-- V6：RAG 回归扩展（文档向量化 + LLM 生成题目 + 知识库问答）
--
-- 背景：阶段 12 下线了旧向量链路（题库靠解析 + 入场组卷）。现按用户要求
-- 恢复 RAG 能力，且确认两项产品决策：
--   1) 上传时选模式：题目清单走原解析；知识文档走向量化 + LLM 生成题目；
--   2) LLM 生成的题目先入 DRAFT，经用户确认后启用为 ACTIVE 才参与组卷。
-- 兼容性：新增列全部带 DEFAULT，存量数据不受影响；不改既有列。
-- =====================================================================

-- 1. question_bank：为 LLM 生成路径补足结构化字段（解析路径这些列保持默认值）
ALTER TABLE question_bank
    ADD COLUMN difficulty varchar(16) NOT NULL DEFAULT 'MEDIUM',
    ADD COLUMN key_points text,
    ADD COLUMN scoring_criteria text,
    ADD COLUMN follow_ups text;

-- 2. knowledge_base：记录知识文档的向量化状态（只有走"知识文档"模式的库才向量化）
--    vectorized_hash 与文档内容 MD5 比对，内容不变则跳过重复向量化（幂等）
ALTER TABLE knowledge_base
    ADD COLUMN source_type varchar(16) NOT NULL DEFAULT 'PARSED',
    ADD COLUMN chunk_count int4 NOT NULL DEFAULT 0,
    ADD COLUMN vectorized_hash varchar(64);

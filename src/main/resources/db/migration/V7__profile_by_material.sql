-- =====================================================================
-- V7：画像按资料归属（上传即分析的基础）
--
-- 背景：画像（code_profile）原本只按 sessionId 归属——同一份简历换一场
-- 面试就要重新分析。现要做"上传即分析、跨会话复用"，画像必须归属资料本身。
--
-- 设计：新增 material_id 列（可空，兼容存量按会话归属的画像）。
--   上传即分析的画像写本列；面试官链路不改——入场 begin 时把按资料存的
--   画像投影（复制）一份到当前 sessionId 下，原有按 sessionId 取数的代码
--   全部照常工作。
-- 兼容：新列 nullable、无默认值，存量数据不受影响；不改既有列。
-- =====================================================================

ALTER TABLE code_profile
    ADD COLUMN material_id varchar(80);

CREATE INDEX idx_code_profile_material_id ON code_profile(material_id);

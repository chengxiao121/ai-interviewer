package com.xiao.aiagent.dto;

import java.util.List;

/**
 * 启用草稿题的请求。
 *
 * @param ids 要启用的题目 id；null 或空 = 启用该库全部 DRAFT（一键全收）
 */
public record EnableDraftsRequest(List<Long> ids) {
}

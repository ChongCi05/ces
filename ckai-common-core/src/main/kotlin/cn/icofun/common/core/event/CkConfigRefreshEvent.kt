package cn.icofun.common.core.event

import org.springframework.context.ApplicationEvent

/**
 * 全局配置刷新事件
 * @param source 事件源
 * @param dataId Nacos 的 DataId (例如 ckai-platform-redis.yaml)
 * @param content 变更后的具体内容 (文本)
 */
class CkConfigRefreshEvent(
    source: Any,
    val dataId: String,
    val content: String
) : ApplicationEvent(source)
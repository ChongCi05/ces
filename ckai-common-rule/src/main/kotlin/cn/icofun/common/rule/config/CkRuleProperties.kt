package cn.icofun.common.rule.config

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "ckai.rule")
class CkRuleProperties {
    /**
     * 是否开启规则引擎
     */
    var enable = true

    /**
     * 表达式缓存大小
     * Aviator 会将 Script 编译成 Java 字节码缓存起来，避免重复编译
     */
    var cacheSize = 500

    var dataId: String = "ckai-rules.aviator"
}
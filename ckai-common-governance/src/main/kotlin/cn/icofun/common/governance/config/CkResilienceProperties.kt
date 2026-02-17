package cn.icofun.common.governance.config

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "ckai.resilience")
class CkResilienceProperties {
    /** 是否开启租户级熔断 */
    var enabled: Boolean = true
    var dataId: String = "ckai-platform-governance.yaml"
    /** 错误阈值（连续失败几次开启熔断） */
    var failureThreshold: Int = 5
    /** 熔断时长（毫秒，熔断开启后多久尝试恢复） */
    var waitDurationInOpenState: Long = 30000L
}
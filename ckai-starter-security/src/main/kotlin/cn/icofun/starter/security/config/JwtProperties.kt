package cn.icofun.starter.security.config

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "ckai.jwt")
data class JwtProperties(
    val enable: Boolean = true,
    // 默认密钥 (必须足够长)
    val secret: String = "ckai-default-secret-key-must-be-very-long-to-be-secure-at-least-32-bytes",

    // 默认过期时间: 24小时
    val expiration: Long = 86400000,
    var dataId: String = "ckai-platform-security.yaml"
)
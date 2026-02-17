package cn.icofun.ckai.gateway.config

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "ckai.gateway.grpc")
data class GrpcConfig(
    val maxChannels: Long = 100,

    // 连接过期时间 (小时)
    val expireHours: Long = 12,

    // KeepAlive 时间 (秒)
    val keepAliveSeconds: Long = 60,

    // 默认后端地址 (兜底用)
    val defaultHost: String = "localhost",
    val defaultPort: Int = 9090
)
package cn.icofun.ckai.gateway.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.bind.ConstructorBinding

@ConfigurationProperties(prefix = "ckai.gateway.saas")
data class SaaSConfig(
    val ingressUrl: String = "http://localhost"
)
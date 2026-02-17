package cn.icofun.ckai.gateway.config

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "ckai.bff")
data class BffProperties(
    var mappings: Map<String, String> = mutableMapOf()
)
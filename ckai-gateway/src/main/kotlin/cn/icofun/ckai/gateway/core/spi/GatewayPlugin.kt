package cn.icofun.ckai.gateway.core.spi

import cn.icofun.ckai.gateway.core.engine.PluginChain
import org.springframework.web.server.ServerWebExchange

interface GatewayPlugin {

    fun getName(): String
    fun getOrder(): Int
    fun shouldSkip(exchange: ServerWebExchange): Boolean = false
    suspend fun execute(exchange: ServerWebExchange, chain: PluginChain)
    fun isCritical(): Boolean = false
}
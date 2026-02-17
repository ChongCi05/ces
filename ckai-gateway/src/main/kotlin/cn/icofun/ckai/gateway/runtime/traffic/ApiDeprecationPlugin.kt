package cn.icofun.ckai.gateway.runtime.traffic

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.api.model.dto.response.StandardApiResponse
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.withContext
import org.springframework.cloud.gateway.route.Route
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import tools.jackson.databind.ObjectMapper
import java.time.ZonedDateTime

/**
 * API 弃用于下线管理插件 (极致增强版)
 * 职责：
 * 1. 弃用告警：通过 Header 提醒客户端迁移。
 * 2. 强制下线：Sunset 到期后自动阻断流量。
 */
@Component
class ApiDeprecationPlugin(
    private val objectMapper: ObjectMapper
) : GatewayPlugin {
    // 1. 对齐插件名称: Core.Plugin.DEPRECATION ("ApiDeprecation")
    override fun getName(): String = "ApiDeprecationPlugin"

    override fun getOrder(): Int = -1000

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val route = exchange.getAttribute<Route>(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR)
        val metadata = route?.metadata ?: emptyMap()

        val isDeprecated = metadata[GatewayConstants.Core.Metadata.DEPRECATED]?.toString()?.toBoolean() ?: false
        if (!isDeprecated) return chain.execute(exchange)

        val sunsetDateStr = metadata[GatewayConstants.Core.Metadata.SUNSET] as? String
        if (!sunsetDateStr.isNullOrBlank()) {
            val isExpired = withContext(Dispatchers.Default) {
                runCatching { ZonedDateTime.parse(sunsetDateStr).isBefore(ZonedDateTime.now()) }.getOrDefault(false)
            }
            if (isExpired) {
                return handleApiExpired(exchange, sunsetDateStr)
            }
        }

        exchange.response.headers.add(GatewayConstants.Http.Header.DEPRECATED, "true")

        val response = exchange.response
        response.headers.add(GatewayConstants.Http.Header.DEPRECATED, GatewayConstants.Basic.VALUE_TRUE)
        sunsetDateStr?.let { exchange.response.headers.add(GatewayConstants.Http.Header.SUNSET, it) }

        chain.execute(exchange)
    }

    /**
     * 🚀 API 强制下线响应处理
     */
    private suspend fun handleApiExpired(exchange: ServerWebExchange, sunsetDate: String) {
        val response = exchange.response
        response.statusCode = HttpStatus.GONE
        response.headers.contentType = MediaType.APPLICATION_JSON

        val apiResponse = StandardApiResponse.fail<Any>(410, "API expired on $sunsetDate").apply {
            traceId = CkContext.getTraceId()
        }

        val bytes = objectMapper.writeValueAsBytes(apiResponse)
        response.writeWith(Mono.just(response.bufferFactory().wrap(bytes))).awaitSingleOrNull()
    }
}
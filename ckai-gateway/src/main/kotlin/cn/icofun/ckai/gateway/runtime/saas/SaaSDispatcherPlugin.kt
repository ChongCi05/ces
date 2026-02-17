package cn.icofun.ckai.gateway.runtime.saas

import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.api.model.dto.event.EventSchema
import cn.icofun.ckai.gateway.config.SaaSConfig
import cn.icofun.ckai.gateway.core.context.SaaSContext
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.withTimeout
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.awaitBodilessEntity
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import java.nio.charset.StandardCharsets

/**
 * SaaS 双模分发器 (重构版)
 * 模式 A (Async): 特定业务类型 -> 包装事件投递至 Ingress -> 返回 202
 * 模式 B (Sync): 默认业务类型 -> 直接放行至下游微服务
 */
@Component
class SaaSDispatcherPlugin(
    webClientBuilder: WebClient.Builder,
    private val saasConfig: SaaSConfig
) : GatewayPlugin {

    private val webClient: WebClient = webClientBuilder.build()

    private val ACCEPTED_BYTES = """{"code":202,"message":"Accepted"}""".toByteArray(StandardCharsets.UTF_8)
    private val SERVICE_BUSY_BYTES =
        """{"code":503,"message":"${GatewayConstants.I18n.Error.SERVICE_BUSY}","data":null}"""
            .toByteArray(StandardCharsets.UTF_8)

    override fun getName() = "SaaSDispatcherPlugin" // 或者使用 GatewayConstants.Core.Plugin.SAAS_DISPATCHER
    override fun getOrder() = 1000

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val saasContext = exchange.attributes[GatewayConstants.Http.Context.SAAS_CONTEXT] as? SaaSContext
            ?: return chain.execute(exchange)

        if (GatewayConstants.Basic.DEFAULT == saasContext.bizType) {
            return chain.execute(exchange)
        }

        val payload = exchange.getAttribute<String>(GatewayConstants.Http.Context.CACHE_REQUEST_BODY) ?: "{}"

        val eventPackage = EventSchema(
            tenantId = saasContext.tenantId,
            bizType = saasContext.bizType,
            traceId = saasContext.traceId,
            payload = payload,
            timestamp = System.currentTimeMillis()
        )

        try {
            dispatchToIngress(eventPackage, exchange)
        } catch (_: Exception) {
            writeFastResponse(exchange, HttpStatus.SERVICE_UNAVAILABLE, SERVICE_BUSY_BYTES)
        }
    }

    /**
     * 将事件投递至 SaaS 摄取网关 (Ingress)
     */
    private suspend fun dispatchToIngress(
        event: EventSchema,
        exchange: ServerWebExchange
    ) {
        val targetUri = "${saasConfig.ingressUrl.trimEnd('/')}/save"

        withTimeout(3000L) {
            webClient.post()
                .uri(targetUri)
                .headers { headers ->
                    headers.set(GatewayConstants.Http.Header.TRACE_ID, event.traceId)
                    headers.set(GatewayConstants.Http.Header.TENANT_ID, event.tenantId)
                }
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(event)
                .retrieve()
                .awaitBodilessEntity()
        }
        writeFastResponse(exchange, HttpStatus.ACCEPTED, ACCEPTED_BYTES)
    }

    private suspend fun writeFastResponse(exchange: ServerWebExchange, status: HttpStatus, bytes: ByteArray) {
        with(exchange.response) {
            statusCode = status
            headers.contentType = MediaType.APPLICATION_JSON
            val buffer = bufferFactory().wrap(bytes)
            writeWith(Mono.just(buffer)).awaitSingleOrNull()
        }
    }
}
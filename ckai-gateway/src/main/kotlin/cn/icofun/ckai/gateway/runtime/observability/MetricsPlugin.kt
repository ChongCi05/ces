package cn.icofun.ckai.gateway.runtime.observability

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.api.model.dto.monitor.GatewayAccessLogDTO
import cn.icofun.ckai.common.monitor.LogProvider
import cn.icofun.ckai.common.monitor.MonitorProvider
import cn.icofun.ckai.common.utils.CkDispatchers
import cn.icofun.ckai.common.utils.IpUtils
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.slf4j.MDCContext
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.cloud.gateway.route.Route
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils
import org.springframework.core.Ordered
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.time.LocalDateTime
import java.util.concurrent.ThreadLocalRandom

@Component
class MetricsPlugin(
    private val monitorProvider: MonitorProvider,
    private val logProvider: LogProvider,
    private val objectMapper: ObjectMapper
) : GatewayPlugin {
    private val log = LoggerFactory.getLogger(this::class.java)

    private val asyncScope = CoroutineScope(CkDispatchers.Virtual + SupervisorJob())

    private companion object {
        const val DISCOVERY_CLIENT_PREFIX = "ReactiveCompositeDiscoveryClient_"
        const val PROBE_RATE = 5 // 5% 探测率
        const val STATUS_OPEN = 1
        const val STATUS_HALF_OPEN = 2
    }

    override fun getName() = "MetricsPlugin" // 建议放入常量池
    override fun getOrder(): Int = Ordered.HIGHEST_PRECEDENCE + 100
    override fun isCritical() = false

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val route = exchange.getAttribute<Route>(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR)
        val routeId = getCleanRouteId(route)
        val status = monitorProvider.getRouteStatus(routeId)

        val shouldBlock = when (status) {
            STATUS_OPEN -> true
            STATUS_HALF_OPEN -> {
                val isProbe = ThreadLocalRandom.current().nextInt(100) < PROBE_RATE
                if (isProbe) {
                    log.info("🐕 [WatchDog] Probing route: {}", routeId)
                    false // 不拦截，放行
                } else {
                    true // 拦截
                }
            }

            else -> false // 正常状态，不拦截
        }

        val tenantId = CkContext.getTenantId()
        val traceId = CkContext.getTraceId()
        val startTime = System.currentTimeMillis()
        var error: Throwable? = null

        try {

            if (shouldBlock) {
                // 🛑 路径 A: 熔断拦截
                writeCircuitError(exchange, traceId)
                // 即使被拦截，也需要记录日志（标记为熔断）
                recordAsync(
                    exchange, startTime, routeId, null, tenantId, traceId,
                    isCircuitBreaker = true
                )
            } else {
                // ✅ 路径 B: 正常执行 (或探活)
                // 只有在这里才调用 chain.execute，且只调用一次
                try {
                    chain.execute(exchange)
                } catch (e: Throwable) {
                    error = e
                    throw e
                } finally {
                    // 无论成功失败，都在这里记录
                    recordAsync(
                        exchange, startTime, routeId, error, tenantId, traceId,
                        isCircuitBreaker = false
                    )
                }
            }

        } catch (e: Throwable) {
            // 外层捕获异常仅为了兜底，通常已经在内部 finally 处理过日志
//            if (error == null) {
//                // 防止重复记录（理论上走不到这里，除非 writeCircuitError 抛异常）
//                error = e
//            }
            throw e
        }
    }

    private suspend fun writeCircuitError(exchange: ServerWebExchange, traceId: String) {
        val response = exchange.response
        if (response.isCommitted) return

        val statusCode = GatewayConstants.Http.Code.SERVICE_UNAVAILABLE

        response.statusCode = HttpStatus.resolve(statusCode)
        response.headers.contentType = MediaType.APPLICATION_JSON

        val errorMap = mapOf(
            "code" to statusCode,
            "message" to GatewayConstants.I18n.Error.SERVICE_BUSY,
            "trace_id" to traceId
        )
        val responseBody = objectMapper.writeValueAsString(errorMap)
        exchange.attributes[GatewayConstants.Http.Context.MASKED_RESPONSE_ATTR] = responseBody
        val buffer = response.bufferFactory().wrap(responseBody.toByteArray())
        response.writeWith(Mono.just(buffer)).awaitSingleOrNull()
    }


    private fun recordAsync(
        exchange: ServerWebExchange,
        startTime: Long,
        routeId: String,
        error: Throwable?,
        tenantId: String,
        traceId: String,
        isCircuitBreaker: Boolean
    ) {
        val request = exchange.request
        val response = exchange.response

        val statusCode = when {
            error != null -> GatewayConstants.Http.Code.INTERNAL_ERROR
            isCircuitBreaker -> GatewayConstants.Http.Code.SERVICE_UNAVAILABLE
            else -> response.statusCode?.value() ?: 200
        }
        val duration = System.currentTimeMillis() - startTime
        val clientIp = IpUtils.getClientIp(exchange) // 你的 IpUtils 已经很稳了
        val targetUri = exchange.getAttribute<URI>(ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR)?.toString()
        val path = request.path.value()
        val method = request.method.name()
        val schema = request.uri.scheme ?: "http"

        val requestBody = exchange.getAttribute<String>(GatewayConstants.Http.Context.CACHE_REQUEST_BODY)
        val responseBody = exchange.getAttribute<String>(GatewayConstants.Http.Context.MASKED_RESPONSE_ATTR)
        val errMsg = error?.message ?: (if (isCircuitBreaker) "Circuit Breaker Triggered" else "")

        asyncScope.launch(MDCContext()) {
            try {
                val accessLog = GatewayAccessLogDTO(
                    traceId = traceId,
                    tenantId = tenantId,
                    routeId = routeId,
                    requestPath = path,
                    requestMethod = method,
                    schemaName = schema,
                    clientIp = clientIp,
                    responseStatus = statusCode,
                    duration = duration,
                    requestTime = LocalDateTime.now(),
                    targetUri = targetUri,
                    requestBody = requestBody,
                    responseBody = responseBody,
                    errorMsg = errMsg
                )

                logProvider.saveAccessLog(accessLog)

                monitorProvider.recordMetrics(routeId, path, statusCode, duration, tenantId)

                if (!isCircuitBreaker && statusCode < 500) {
                    monitorProvider.tryCloseCircuit(routeId)
                }
            } catch (e: Exception) {
                log.error("❌ Metrics Async Record Failed: {}", e.message)
            } finally {
                MDC.clear()
            }
        }
    }

    private fun getCleanRouteId(route: Route?): String {
        val rawId = route?.id ?: GatewayConstants.Basic.UNKNOWN
        return if (rawId.startsWith(DISCOVERY_CLIENT_PREFIX)) {
            rawId.replace(DISCOVERY_CLIENT_PREFIX, GatewayConstants.Basic.EMPTY)
        } else rawId
    }
}
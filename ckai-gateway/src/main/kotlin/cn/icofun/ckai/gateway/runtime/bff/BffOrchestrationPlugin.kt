package cn.icofun.ckai.gateway.runtime.bff

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.exception.BusinessException
import cn.icofun.ckai.api.exception.GlobalErrorCode
import cn.icofun.ckai.api.model.dto.response.StandardApiResponse
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.slf4j.LoggerFactory
import org.springframework.core.io.buffer.DataBufferUtils
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import tools.jackson.databind.ObjectMapper
import java.nio.charset.StandardCharsets

@Component
class BffOrchestrationPlugin(
    private val engine: BffOrchestratorEngine,
    private val objectMapper: ObjectMapper
) : GatewayPlugin {

    private val log = LoggerFactory.getLogger(this::class.java)

    override fun getName() = "BffOrchestrationPlugin"

    // 🚀 优先级极高，必须在负载均衡和普通路由之前执行
    override fun getOrder() = -2000

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val request = exchange.request
        val path = exchange.request.path.value()

        // 1. 判定是否为编排端点
        if (path != "/api/bff/orchestrate" || exchange.request.method != HttpMethod.POST) {
            return chain.execute(exchange)
        }

        log.info("🧩 [BFF] Orchestration Request Captured | Trace: {}", CkContext.getTraceId())

        val contentLength = request.headers.contentLength
        if (contentLength > 1024 * 64) { // 超过64KB直接干掉
            throw BusinessException(GlobalErrorCode.PARAM_ERROR, "编排脚本体积超过限制")
        }
        try {
            val body = exchange.request.body.collectList().flatMap { buffers ->
                val combined = exchange.response.bufferFactory().join(buffers)
                val bytes = ByteArray(combined.readableByteCount())
                combined.read(bytes)
                DataBufferUtils.release(combined)
                Mono.just(String(bytes, StandardCharsets.UTF_8))
            }.awaitSingle()

            val bffRequest = objectMapper.readValue(body, BffRequest::class.java)

            val externalContext = mutableMapOf<String, Any>()
            externalContext["headers"] = request.headers.toSingleValueMap()
            externalContext["queryParams"] = request.queryParams.toSingleValueMap()

            exchange.getAttribute<Any>("CK_USER_INFO")?.let {
                externalContext["user"] = it
            }

            val result = engine.orchestrate(bffRequest, externalContext)

            val apiResponse = StandardApiResponse.success(
                data = result.data,
                traceId = CkContext.getTraceId()
            ).apply {
                // 如果有子任务失败，记录到响应中
                this.partialFailures = result.failures.ifEmpty { null }
            }

            // 4. 写回响应数据
            writeFinalResponse(exchange, apiResponse)

        } catch (e: Exception) {
            log.error("❌ [BFF] Execution Error: {}", e.message)
            // 抛出异常由 GlobalExceptionHandler 渲染
            throw e
        }
    }

    private suspend fun writeFinalResponse(
        exchange: ServerWebExchange,
        apiResponse: StandardApiResponse<Map<String, Any?>>
    ) {
        val response = exchange.response
        response.statusCode = HttpStatus.OK
        response.headers.contentType = MediaType.APPLICATION_JSON

        val bytes = objectMapper.writeValueAsBytes(apiResponse)
        val buffer = response.bufferFactory().wrap(bytes)

        // 写回数据，触发响应过滤器链（脱敏等）
        response.writeWith(Mono.just(buffer)).awaitSingleOrNull()
    }
}
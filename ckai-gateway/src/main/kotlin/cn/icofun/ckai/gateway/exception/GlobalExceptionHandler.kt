package cn.icofun.ckai.gateway.exception

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.exception.BusinessException
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.api.model.dto.response.StandardApiResponse
import cn.icofun.ckai.gateway.runtime.traffic.loadbalancer.HealthCheckManager
import com.googlecode.aviator.AviatorEvaluator
import io.github.resilience4j.circuitbreaker.CallNotPermittedException
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.reactor.mono
import org.slf4j.LoggerFactory
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono
import tools.jackson.databind.ObjectMapper
import java.io.IOException
import java.net.ConnectException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeoutException

@Component
@Order(-2)
class GlobalExceptionHandler(
    private val objectMapper: ObjectMapper,
    private val healthCheckManager: HealthCheckManager
) : ErrorWebExceptionHandler {

    private val logger = LoggerFactory.getLogger(this::class.java)

    override fun handle(exchange: ServerWebExchange, ex: Throwable): Mono<Void> = mono {
        val response = exchange.response

        if (response.isCommitted) {
            throw ex
        }

        response.headers.contentType = MediaType.APPLICATION_JSON

        val traceId = try {
            CkContext.getTraceId()
        } catch (_: Exception) {
            exchange.request.headers.getFirst(GatewayConstants.Http.Header.TRACE_ID)
                ?: "err-${System.currentTimeMillis()}"
        }

        val (httpStatus, bizCode, finalMessage) = resolveException(
            exchange,
            ex
        )

        val acceptHeader = exchange.request.headers.accept
        val isHtmlRequest = acceptHeader.contains(MediaType.TEXT_HTML)

        response.statusCode = httpStatus

        if (isHtmlRequest) {
            renderHtmlResponse(exchange, httpStatus, bizCode, finalMessage, traceId)
        } else {
            renderJsonResponse(exchange, bizCode, finalMessage, traceId)
        }
    }.then()

    /**
     * 深度解析异常类型
     */
    private suspend fun resolveException(exchange: ServerWebExchange, ex: Throwable): Triple<HttpStatus, Int, String> {
        val targetInstanceId = exchange.getAttribute<String>(GatewayConstants.Http.Context.TARGET_INSTANCE_ID)
        val targetServiceId = exchange.getAttribute<String>("ckai.target.service.id")

        return when (ex) {
            is BusinessException -> {
                val status = HttpStatus.resolve(ex.httpStatus) ?: HttpStatus.BAD_REQUEST
                Triple(status, ex.code, ex.message ?: "Business Error")
            }

            is CallNotPermittedException -> {
                Triple(HttpStatus.SERVICE_UNAVAILABLE, 50301, "服务熔断中：系统正在自动隔离故障实例")
            }

            is TimeoutException,
            is ConnectException,
            is IOException -> {
                if (targetInstanceId != null) {
                    // ⚡️ 发现实例级故障，立即通知 HealthCheckManager 执行指数退避隔离
                    healthCheckManager.markUnhealthy(targetInstanceId,targetServiceId)
                    logger.error("🛡️ [Self-Healing] Detected instance failure, triggering isolation: {}", targetInstanceId)
                }

                Triple(HttpStatus.GATEWAY_TIMEOUT, 50401, "后端响应异常，已自动隔离故障节点")
            }

            is ResponseStatusException -> {
                val status = HttpStatus.resolve(ex.statusCode.value()) ?: HttpStatus.INTERNAL_SERVER_ERROR
                val bizCode = if (status == HttpStatus.NOT_FOUND) 40400 else status.value()
                Triple(status, bizCode, "Gateway Node: ${status.reasonPhrase}")
            }

            else -> {
                logger.error("🔥 [CriticalError] Trace: {} | Msg: {}", CkContext.getTraceId(), ex.message, ex)
                Triple(HttpStatus.INTERNAL_SERVER_ERROR, 50000, "系统开小差了，请稍后再试")
            }
        }
    }

    /**
     * 🚀 使用 Aviator 动态渲染 HTML 维护页面
     */
    private suspend fun renderHtmlResponse(
        exchange: ServerWebExchange,
        status: HttpStatus,
        bizCode: Int,
        message: String,
        traceId: String
    ) {
        val response = exchange.response
        response.headers.contentType = MediaType.TEXT_HTML

        // Aviator 动态变量
        val env = mapOf(
            "title" to (if (status.is5xxServerError) "系统维护中" else "请求受阻"),
            "code" to bizCode,
            "message" to message,
            "traceId" to traceId,
            "path" to exchange.request.path.value()
        )

        // 使用 Aviator 渲染简易 HTML 模板（实际生产可配合 ResourceLoader 加载外部 HTML）
        val htmlTemplate = """
            '<html><head><title>' + title + '</title>
            <style>body{font-family:sans-serif;background:#f4f7f9;display:flex;justify-content:center;align-items:center;height:100vh;margin:0;}
            .card{background:white;padding:40px;border-radius:12px;box-shadow:0 10px 25px rgba(0,0,0,0.05);text-align:center;max-width:500px;}
            h1{color:#e74c3c;margin-bottom:10px;} .trace{font-size:12px;color:#999;margin-top:20px;padding:10px;background:#f9f9f9;border-radius:4px;}</style>
            </head><body><div class="card"><h1>' + (code == 50301 ? "🔒 " : "⚠️ ") + title + '</h1>
            <p style="color:#666;">' + message + '</p>
            <div class="trace">追踪 ID: ' + traceId + '<br/>路径: ' + path + '</div>
            <p><a href="javascript:location.reload()" style="color:#3498db;text-decoration:none;">刷新页面</a></p>
            </div></body></html>'
        """.trimIndent()

        val renderedHtml = AviatorEvaluator.execute(htmlTemplate, env).toString()
        val buffer = response.bufferFactory().wrap(renderedHtml.toByteArray(StandardCharsets.UTF_8))
        response.writeWith(Mono.just(buffer)).awaitSingleOrNull()
    }

    private suspend fun renderJsonResponse(
        exchange: ServerWebExchange,
        bizCode: Int,
        message: String,
        traceId: String
    ) {
        val response = exchange.response
        response.headers.contentType = MediaType.APPLICATION_JSON

        val result = StandardApiResponse.fail<Any>(bizCode, message).apply {
            this.traceId = traceId
        }

        val bytes = objectMapper.writeValueAsBytes(result)
        val buffer = response.bufferFactory().wrap(bytes)
        response.writeWith(Mono.just(buffer)).awaitSingleOrNull()
    }
}
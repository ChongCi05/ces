package cn.icofun.ckai.gateway.runtime.traffic.endpoint

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.dto.response.StandardApiResponse
import org.slf4j.LoggerFactory
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ServerWebExchange

/**
 * 熔断降级公共端点
 * 当后端服务不可用时，网关转发至此，返回标准降级 JSON
 */
@RestController
class FallbackController {
    private val log = LoggerFactory.getLogger(this::class.java)

    @RequestMapping("/fallback")
    suspend fun userFallback(exchange: ServerWebExchange): ResponseEntity<Any> {
        val traceId = CkContext.getTraceId()

        val exception = exchange.getAttribute<Throwable>(ServerWebExchangeUtils.CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR)

        val originalPath = exchange.request.path.value()

        log.error("🛑 [Gateway-Shield] Fallback Triggered | Trace: $traceId | Path: $originalPath | Reason: ${exception?.javaClass?.simpleName}")

        val acceptHeader = exchange.request.headers.accept

        return if (acceptHeader.contains(MediaType.TEXT_HTML)) {
            val html = renderHtmlErrorPage(exception, originalPath, traceId)
            ResponseEntity.status(getHttpStatus(exception))
                .contentType(MediaType.TEXT_HTML)
                .body(html)
        } else {
            val apiResponse = buildErrorResponse(exception, originalPath, traceId)
            ResponseEntity.status(getHttpStatus(exception))
                .contentType(MediaType.APPLICATION_JSON)
                .body(apiResponse)
        }
    }

    /**
     * 根据异常提取正确的 HTTP 状态码
     */
    private fun getHttpStatus(ex: Throwable?): HttpStatus = when (ex) {
        is java.util.concurrent.TimeoutException -> HttpStatus.GATEWAY_TIMEOUT
        is io.github.resilience4j.circuitbreaker.CallNotPermittedException -> HttpStatus.SERVICE_UNAVAILABLE
        else -> HttpStatus.INTERNAL_SERVER_ERROR
    }

    private fun buildErrorResponse(ex: Throwable?, path: String, traceId: String): StandardApiResponse<Any> {
        // 根据异常类型返回不同的提示，这是提升用户体验的关键
        val (code, msgKey, subType) = when (ex) {
            is java.util.concurrent.TimeoutException -> {
                // 情况 A：下游活着，但是太慢了 (504 语义)
                Triple(504, "请求处理超时，请稍后重试", "TIMEOUT")
            }

            is io.github.resilience4j.circuitbreaker.CallNotPermittedException -> {
                // 情况 B：熔断器已开启，直接拒绝访问 (503 语义)
                Triple(503, "系统正在自动隔离故障，请稍后再试", "CIRCUIT_BREAKER_OPEN")
            }


            else -> {
                // 情况 C：连接被拒绝、服务挂了等
                Triple(500, "后端服务暂时不可用", "BACKEND_ERROR")
            }
        }

        return StandardApiResponse.fail<Any>(code, msgKey).apply {
            this.traceId = traceId
            this.data = mapOf(
                "path" to path,
                "type" to subType,
                "suggestion" to (if (code == 504) "建议缩短查询范围" else "请联系运维确认服务状态"),
                "timestamp" to System.currentTimeMillis()
            )
        }
    }

    /**
     * 🚀 核心改进 3：为网页用户返回友好的错误页面
     */
    private fun renderHtmlErrorPage(ex: Throwable?, path: String, traceId: String): String {
        val title = if (ex is java.util.concurrent.TimeoutException) "处理超时" else "系统繁忙"
        return """
            <html>
                <head><title>$title - CKAI Gateway</title></head>
                <body style="font-family: sans-serif; padding: 50px; text-align: center;">
                    <div style="border: 1px solid #ddd; display: inline-block; padding: 30px; border-radius: 10px;">
                        <h1 style="color: #e74c3c;">⚠️ $title</h1>
                        <p>抱歉，当前请求无法按时完成。</p>
                        <div style="background: #f9f9f9; padding: 10px; font-size: 12px; color: #666;">
                            Trace ID: $traceId <br/>
                            Path: $path
                        </div>
                        <p><a href="javascript:location.reload()">重新尝试</a> | <a href="/">返回首页</a></p>
                    </div>
                </body>
            </html>
        """.trimIndent()
    }
}
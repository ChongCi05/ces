package cn.icofun.common.web.interceptor

import cn.icofun.common.core.context.CkContext
import cn.icofun.common.core.result.R
import cn.icofun.common.governance.limit.CkTenantRateLimiter
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.servlet.HandlerInterceptor
import tools.jackson.databind.ObjectMapper

/**
 * 多租户动态限流拦截器
 */
class CkTenantRateLimitInterceptor(
    private val rateLimiter: CkTenantRateLimiter,
    private val objectMapper: ObjectMapper
) : HandlerInterceptor {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        val path = request.requestURI
        val tenantId = CkContext.getTenantId() ?: "unknown"

        // 执行限流判断
        if (!rateLimiter.tryAcquire(path)) {
            val traceId = CkContext.getTraceId() ?: "n/a"
            log.warn("⚠️ [Rate-Limit] Tenant: $tenantId, Path: $path, TraceId: $traceId - 请求过于频繁已拦截")

            // 被限流了，返回 429
            response.status = HttpStatus.TOO_MANY_REQUESTS.value()
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.characterEncoding = "UTF-8"

            val result = R.fail<Any>(429, "服务器繁忙，请稍后再试 (Tenant Quota Exceeded)")

            response.writer.use { writer ->
                writer.write(objectMapper.writeValueAsString(result))
            }

            return false
        }

        return true
    }
}
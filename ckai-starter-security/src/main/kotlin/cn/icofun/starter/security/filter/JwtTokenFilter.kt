package cn.icofun.starter.security.filter

import cn.icofun.common.core.context.CkContext
import cn.icofun.common.core.context.SaaSContextData
import cn.icofun.common.core.model.constants.GatewayConstants
import cn.icofun.starter.security.utils.JwtUtils
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kotlinx.coroutines.runBlocking
import org.springframework.web.filter.OncePerRequestFilter
import java.util.*

/**
 * 安全认证过滤器
 * 职责：解析 JWT 并将其绑定到 ScopedValue 上下文
 */
class JwtTokenFilter(
    private val jwtUtils: JwtUtils
) : OncePerRequestFilter() {

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        chain: FilterChain
    ) {
        val userId = request.getHeader(GatewayConstants.Http.Header.USER_ID)

        if (!userId.isNullOrBlank()) {

            val tenantId = request.getHeader(GatewayConstants.Http.Header.TENANT_ID) ?: CkContext.get().tenantId
            val userName = request.getHeader(GatewayConstants.Http.Header.USER_NAME)

            val enrichedData = CkContext.get().copy(
                userId = userId,
                userName = userName,
                tenantId = tenantId
            )

            CkContext.run(enrichedData) {
                chain.doFilter(request, response)
            }
            return
        }

        val token = request.getHeader(GatewayConstants.Auth.JWT.HEADER)
            ?.takeIf { it.startsWith(GatewayConstants.Auth.JWT.PREFIX) }
            ?.removePrefix(GatewayConstants.Auth.JWT.PREFIX)
            ?.trim()

        if (token.isNullOrBlank()) {
            bindAnonymousContext(request, chain, response)
            return
        }

        try {
            val decodedData = runBlocking { jwtUtils.parseToContext(token) }

            val enrichedData = CkContext.get().copy(
                userId = decodedData.userId,
                userName = decodedData.userName,
                tenantId = decodedData.tenantId
            )

            CkContext.run(enrichedData) {
                chain.doFilter(request, response)
            }
        } catch (_: Exception) {
            // Token 失效或解析失败，直接交给后续安全链处理（通常会返回 401）
            bindAnonymousContext(request, chain, response)
        }
    }

    /**
     * 绑定匿名上下文
     * 确保即使没有登录，全链路监控 (TraceId) 和 基础租户逻辑 依然正常
     */
    private fun bindAnonymousContext(request: HttpServletRequest, chain: FilterChain, response: HttpServletResponse) {
        val anonymousData = SaaSContextData(
            traceId = request.getHeader(GatewayConstants.Http.Header.TRACE_ID) ?: UUID.randomUUID().toString(),
            tenantId = request.getHeader(GatewayConstants.Http.Header.TENANT_ID)
                ?: GatewayConstants.Basic.DEFAULT_TENANT_ID
        )
        CkContext.run(anonymousData) {
            chain.doFilter(request, response)
        }
    }
}
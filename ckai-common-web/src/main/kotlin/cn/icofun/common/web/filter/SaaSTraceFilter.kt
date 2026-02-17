package cn.icofun.common.web.filter

import cn.icofun.common.core.context.CkContext
import cn.icofun.common.core.context.SaaSContextData
import cn.icofun.common.core.model.constants.GatewayConstants
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.web.filter.OncePerRequestFilter
import java.util.UUID

class SaaSTraceFilter : OncePerRequestFilter() {

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val traceId = request.getHeader(GatewayConstants.Http.Header.TRACE_ID)
            ?.takeIf { it.isNotBlank() } ?: generateTraceId()

        val tenantId = request.getHeader(GatewayConstants.Http.Header.TENANT_ID) ?: GatewayConstants.Basic.DEFAULT_TENANT_ID

        val contextData = SaaSContextData(
            traceId = traceId,
            tenantId = tenantId,
            // 顺手带上其他非敏感 Header
            locale = request.getHeader(GatewayConstants.Http.Header.LOCALE),
            appInfo = request.getHeader(GatewayConstants.Http.Header.APP_INFO),
            grayVersion = request.getHeader(GatewayConstants.Http.Header.GRAY_VERSION)
        )

        response.setHeader(GatewayConstants.Http.Header.TRACE_ID, traceId)

        try {
            setupMDC(contextData)

            // 使用我们整合后的 CkContext (ScopedValue)
            CkContext.run(contextData) {
                chain.doFilter(request, response)
            }
        } finally {
            clearMDC()
        }



    }

    private fun setupMDC(data: SaaSContextData) {
        MDC.put(GatewayConstants.Http.Context.TRACE_ID, data.traceId)
        MDC.put(GatewayConstants.Http.Context.TENANT_ID, data.tenantId)
        data.userId?.let { MDC.put(GatewayConstants.Http.Context.USER_ID, it) }
    }

    private fun clearMDC() {
        MDC.remove(GatewayConstants.Http.Context.TRACE_ID)
        MDC.remove(GatewayConstants.Http.Context.TENANT_ID)
        MDC.remove(GatewayConstants.Http.Context.USER_ID)
    }

    private fun generateTraceId(): String {
        // 性能提示：在高并发下 UUID.randomUUID() 可能会成为瓶颈，可以使用 Snowflake 或随机 Long
        return UUID.randomUUID().toString().replace("-", "")
    }
}
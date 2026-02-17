package cn.icofun.ckai.gateway.config

import cn.icofun.ckai.api.context.CkContextElement
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.common.context.CkMdcContextElement
import org.slf4j.LoggerFactory
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Mono
import java.util.concurrent.ThreadLocalRandom

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class TraceIdWebFilter : WebFilter {
    private val log = LoggerFactory.getLogger(this::class.java)
    override fun filter(exchange: ServerWebExchange, chain: WebFilterChain): Mono<Void> {
        val request = exchange.request

        val traceId = request.headers.getFirst(GatewayConstants.Http.Header.TRACE_ID)
            ?.ifBlank { null }
            ?: generateFastTraceId()

        val tenantId = request.headers.getFirst(GatewayConstants.Http.Header.TENANT_ID)
            ?: GatewayConstants.Basic.DEFAULT

        exchange.response.headers.set(GatewayConstants.Http.Header.TRACE_ID, traceId)

        val mutatedExchange = exchange.mutate()
            .request(
                request.mutate()
                    .header(GatewayConstants.Http.Header.TRACE_ID, traceId)
                    .header(GatewayConstants.Http.Header.TENANT_ID, tenantId)
                    .build()
            ).build()

        return chain.filter(mutatedExchange)
            .contextWrite { ctx ->
                ctx.put(CkContextElement.Key, CkContextElement(tenantId, traceId))
                    .put(CkMdcContextElement.Key, CkMdcContextElement(tenantId, traceId))
                    .put(GatewayConstants.Http.Header.TRACE_ID, traceId)
                    .put(GatewayConstants.Http.Header.TENANT_ID, tenantId)
            }

    }

    private fun generateFastTraceId(): String {
        val random = ThreadLocalRandom.current()
        return "%016x%016x".format(random.nextLong(), random.nextLong())
    }
}
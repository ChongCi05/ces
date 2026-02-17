package cn.icofun.ckai.gateway.runtime.observability

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import io.micrometer.observation.Observation
import org.springframework.cloud.gateway.route.Route
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils
import org.springframework.core.Ordered
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange

private const val TAG_ROUTE_ID = "routeId"
private const val TAG_TENANT_ID = "tenantId"

/**
 * 链路追踪与监控标签注入插件
 * 100% 对齐重构版 GatewayConstants
 */
@Component
class TracePlugin : GatewayPlugin {
    override fun getName() = "TracePlugin"
    override fun getOrder(): Int = Ordered.LOWEST_PRECEDENCE - 800


    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        try {
            chain.execute(exchange)
        } finally {
            enrichObservation(
                exchange,
                CkContext.getTenantId(),
                CkContext.getTraceId()
            )
        }
    }

    private fun enrichObservation(
        exchange: ServerWebExchange,
        tenantId: String,
        traceId: String
    ) {
        val observation = exchange.getAttribute<Observation>(ServerWebExchangeUtils.GATEWAY_OBSERVATION_ATTR) ?: return

        val route = exchange.getAttribute<Route>(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR)
        val routeId = route?.id ?: GatewayConstants.Basic.UNKNOWN

        observation.scoped {
            // 注入低基数 Tag (用于聚合指标)
            observation.lowCardinalityKeyValue(TAG_ROUTE_ID, routeId)
            observation.lowCardinalityKeyValue(TAG_TENANT_ID, tenantId.ifBlank { "anonymous" })

            // 注入高基数 Tag (用于 Trace 查询)
            observation.highCardinalityKeyValue(GatewayConstants.Http.Context.TRACE_ID, traceId)
            observation.highCardinalityKeyValue(GatewayConstants.Http.Header.TENANT_ID, tenantId)
        }
    }
}
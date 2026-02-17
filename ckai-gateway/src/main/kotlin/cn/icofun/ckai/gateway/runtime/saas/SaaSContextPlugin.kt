package cn.icofun.ckai.gateway.runtime.saas

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.common.context.CkMdcContextElement
import cn.icofun.ckai.gateway.core.context.SaaSContext
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import kotlinx.coroutines.withContext
import org.springframework.cloud.gateway.route.Route
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils
import org.springframework.core.Ordered
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange

/**
 * SaaS 上下文构建插件
 * 负责租户身份识别、元数据注入及 Header 回填
 */
@Component
class SaaSContextPlugin : GatewayPlugin {

    private companion object {
        const val METADATA_BIZ_TYPE = "biz_type"
    }

    override fun getName() = "SaaSContextPlugin"

    // 优先级极高，确保在鉴权和限流插件之前运行
    override fun getOrder() = Ordered.HIGHEST_PRECEDENCE

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val tenantId = CkContext.getTenantId()
        val traceId = CkContext.getTraceId()

        val route = exchange.getAttribute<Route>(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR)
        val bizType = route?.metadata?.get(METADATA_BIZ_TYPE) as? String
            ?: GatewayConstants.Basic.DEFAULT

        exchange.attributes[GatewayConstants.Http.Context.BIZ_TYPE] = bizType

        val combinedContext = CkContext.asCoroutineElement(tenantId, traceId) +
                CkMdcContextElement(tenantId, traceId)

        val saasContext = SaaSContext(
            tenantId = tenantId,
            traceId = traceId,
            bizType = bizType
        )

        exchange.attributes[GatewayConstants.Http.Context.SAAS_CONTEXT] = saasContext

        withContext(combinedContext) {
            chain.execute(exchange)
        }
    }
}
package cn.icofun.ckai.gateway.runtime.traffic

import cn.icofun.ckai.api.context.CkContext
import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.common.utils.CkExpressionEvaluator
import cn.icofun.ckai.gateway.core.engine.PluginChain
import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import org.springframework.cloud.gateway.route.Route
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import java.util.concurrent.ThreadLocalRandom

/**
 * 灰度发布插件
 * 100% 对齐重构版常量池，实现基于权重的流量版本标记
 */
@Component
class GrayReleasePlugin(
    private val ruleExecutor: CkExpressionEvaluator
) : GatewayPlugin {
    override fun getName(): String = "GrayReleasePlugin"
    override fun getOrder(): Int = -10

    override suspend fun execute(exchange: ServerWebExchange, chain: PluginChain) {
        val route = exchange.getAttribute<Route>(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR)
        val metadata = route?.metadata ?: emptyMap()

        // 2. 对齐元数据开关: Core.Metadata.GRAY_ENABLED
        val enabled = metadata["gray_enabled"] as? Boolean ?: false
        if (!enabled) return chain.execute(exchange)

        val grayRule = metadata["gray_rule"] as? String
        val grayVersion =
            metadata[GatewayConstants.Core.Metadata.GRAY_VERSION] as? String ?: return chain.execute(exchange)

        val isHit = if (!grayRule.isNullOrBlank()) {
            val env = mutableMapOf<String, Any>(
                "tenantId" to CkContext.getTenantId(),
                "weight" to ThreadLocalRandom.current().nextInt(100)
            )
            ruleExecutor.judge(grayRule, env)
        } else {
            val weight = metadata["gray_weight"]?.toString()?.toIntOrNull() ?: 0
            ThreadLocalRandom.current().nextInt(100) < weight
        }

        if (isHit) {
            val mutatedRequest = exchange.request.mutate()
                .header(GatewayConstants.Http.Header.GRAY_VERSION, grayVersion)
                .build()
            chain.execute(exchange.mutate().request(mutatedRequest).build())
        } else {
            chain.execute(exchange)
        }
    }
}
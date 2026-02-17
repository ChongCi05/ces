package cn.icofun.ckai.gateway.core.filter

import cn.icofun.ckai.api.model.constants.GatewayConstants
import org.springframework.cloud.client.ServiceInstance
import org.springframework.cloud.client.loadbalancer.Response
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils
import org.springframework.core.Ordered
import org.springframework.stereotype.Component
import org.springframework.web.server.CoWebFilter
import org.springframework.web.server.CoWebFilterChain
import org.springframework.web.server.ServerWebExchange

/**
 * 负载均衡后置染色过滤器
 * 职责：在 LoadBalancerClientFilter 执行完后，提取被选中的实例 ID
 */
@Component
class PostLoadBalancerFilter : CoWebFilter(), Ordered {

    override fun getOrder(): Int = 10151 // 必须在 LoadBalancerClientFilter (10150) 之后执行

    override suspend fun filter(exchange: ServerWebExchange, chain: CoWebFilterChain) {
        // 1. 获取 Spring Cloud Gateway 负载均衡器的结果
        val lbResponse = exchange.getAttribute<Response<ServiceInstance>>(
            ServerWebExchangeUtils.GATEWAY_LOADBALANCER_RESPONSE_ATTR
        )

        if (lbResponse != null && lbResponse.hasServer()) {
            val instance = lbResponse.server
            val uniqueId = instance?.metadata?.get("instanceId")
                ?: "${instance?.serviceId}@${instance?.host}:${instance?.port}"

            exchange.attributes[GatewayConstants.Http.Context.TARGET_INSTANCE_ID] = uniqueId

            instance?.serviceId?.let {
                exchange.attributes["ckai.target.service.id"] = it
            }

        }

        return chain.filter(exchange)
    }
}
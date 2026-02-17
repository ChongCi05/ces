package cn.icofun.ckai.gateway.core.engine

import cn.icofun.ckai.gateway.core.spi.GatewayPlugin
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.reactor.awaitSingleOrNull
import kotlinx.coroutines.reactor.mono
import org.springframework.cloud.gateway.filter.GatewayFilterChain
import org.springframework.cloud.gateway.filter.GlobalFilter
import org.springframework.core.Ordered
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import reactor.core.publisher.Mono

@Component
class GatewayPluginRunner(
    pluginList: List<GatewayPlugin>,
    private val meterRegistry: MeterRegistry
) : GlobalFilter, Ordered {
    private val sortedPlugins = pluginList.sortedBy { it.getOrder() }

    override fun filter(exchange: ServerWebExchange, chain: GatewayFilterChain): Mono<Void> {

        return mono {
            val pluginChain = PluginChain(sortedPlugins, meterRegistry = meterRegistry)

            try {
                pluginChain.execute(exchange)

                if (exchange.response.isCommitted) {
                    return@mono null
                }
                chain.filter(exchange).awaitSingleOrNull()
            } catch (e: Exception) {
                throw e
            }
            null
        }
    }

    override fun getOrder(): Int = Ordered.HIGHEST_PRECEDENCE + 200
}
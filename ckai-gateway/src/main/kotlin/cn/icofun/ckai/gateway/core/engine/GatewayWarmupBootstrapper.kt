package cn.icofun.ckai.gateway.core.engine

import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.cloud.client.discovery.DiscoveryClient
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory
import org.springframework.stereotype.Component

/**
 * 网关启动预热脚本
 * 职责：网关启动时自动同步所有微服务实例的元数据，预填充负载均衡缓存
 */
@Component
class GatewayWarmupBootstrapper(
    private val discoveryClient: DiscoveryClient,
    private val loadBalancerClientFactory: LoadBalancerClientFactory
) : ApplicationRunner {
    private val log = LoggerFactory.getLogger(this::class.java)

    override fun run(args: ApplicationArguments) {
        log.info("🚀 [Warmup] Starting Gateway LoadBalancer Pre-sync...")

        try {
            val services = discoveryClient.services

            services.forEach { serviceId ->
                val supplierProvider = loadBalancerClientFactory
                    .getLazyProvider(serviceId, ServiceInstanceListSupplier::class.java)

                supplierProvider.getIfAvailable()?.get()?.subscribe {
                    log.debug("📡 [Warmup] Pre-fetched instances for service: {}", serviceId)
                }
            }
            log.info("✅ [Warmup] Successfully synced {} services.", services.size)
        } catch (e: Exception) {
            log.error("❌ [Warmup] Failed to sync discovery data: {}", e.message)
        }
    }
}
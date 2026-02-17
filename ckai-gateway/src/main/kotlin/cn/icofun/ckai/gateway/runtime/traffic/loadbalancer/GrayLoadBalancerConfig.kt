package cn.icofun.ckai.gateway.runtime.traffic.loadbalancer

import cn.icofun.ckai.api.model.constants.GatewayConstants
import cn.icofun.ckai.gateway.utils.CkExpressionEvaluator
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.cloud.client.ServiceInstance
import org.springframework.cloud.loadbalancer.core.ReactorLoadBalancer
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory
import org.springframework.context.annotation.Bean
import org.springframework.core.env.Environment

class GrayLoadBalancerConfig {

    @Bean
    fun reactorServiceInstanceLoadBalancer(
        environment: Environment,
        loadBalancerClientFactory: LoadBalancerClientFactory,
        healthCheckManager: HealthCheckManager,
        ruleExecutor: CkExpressionEvaluator,
        meterRegistry: MeterRegistry
    ): ReactorLoadBalancer<ServiceInstance> {
        val name = environment.getProperty(LoadBalancerClientFactory.PROPERTY_NAME)
            ?: GatewayConstants.Governance.LoadBalance.DEFAULT_NAME

        return GrayLoadBalancer(
            loadBalancerClientFactory.getLazyProvider(name, ServiceInstanceListSupplier::class.java),
            name,
            healthCheckManager,
            ruleExecutor,
            meterRegistry
        )
    }
}
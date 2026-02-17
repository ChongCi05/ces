package cn.icofun.ckai.gateway.config

import cn.icofun.ckai.gateway.runtime.traffic.loadbalancer.GrayLoadBalancerConfig
import org.springframework.cloud.loadbalancer.annotation.LoadBalancerClients
import org.springframework.context.annotation.Configuration

@Configuration
@LoadBalancerClients(defaultConfiguration = [GrayLoadBalancerConfig::class])
class LoadBalancerAutoConfiguration
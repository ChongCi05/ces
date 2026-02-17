package cn.icofun.common.governance.config

import cn.icofun.common.governance.aspect.CkTenantResilienceAspect
import cn.icofun.common.governance.limit.CkTenantRateLimiter
import cn.icofun.common.governance.resilience.CkTenantResilienceRegistry
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Import

@AutoConfiguration
// 🌟 激活你上传的 CkResilienceProperties 配置属性
@EnableConfigurationProperties(CkResilienceProperties::class)
// 🌟 强制导入限流器、熔断注册表和 AOP 切面
@Import(
    CkTenantRateLimiter::class,
    CkTenantResilienceRegistry::class,
    CkTenantResilienceAspect::class
)
// 只有在配置文件中未显式关闭 governance 时才生效
@ConditionalOnProperty(prefix = "ckai.governance", name = ["enabled"], matchIfMissing = true)
class CkGovernanceAutoConfiguration {
}
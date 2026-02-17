package cn.icofun.common.governance.aspect

import cn.icofun.common.core.context.CkContext
import cn.icofun.common.governance.resilience.CkTenantResilienceRegistry
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.springframework.stereotype.Component

@Aspect
@Component
class CkTenantResilienceAspect(private val registry: CkTenantResilienceRegistry) {

    // 拦截所有的 Service 层方法，或者你可以自定义注解 @CkCircuitBreaker
    @Around("execution(* cn.icofun..service..*.*(..))")
    fun around(joinPoint: ProceedingJoinPoint): Any? {
        if (!registry.properties.enabled) return joinPoint.proceed()

        val tenantId = CkContext.getTenantId() ?: "default"
        val methodKey = joinPoint.signature.toShortString()

        // 1. 检查是否处于熔断
        if (registry.isBroken(tenantId, methodKey)) {
            throw RuntimeException("租户级服务熔断: 该租户请求过于频繁或该租户数据异常，请稍后再试")
        }

        return try {
            val result = joinPoint.proceed()
            registry.recordSuccess(tenantId, methodKey)
            result
        } catch (e: Exception) {
            // 2. 只有发生严重异常（非业务异常）才触发熔断逻辑
            registry.recordFailure(tenantId, methodKey)
            throw e
        }
    }
}
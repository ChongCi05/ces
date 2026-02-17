package cn.icofun.common.web.config

import cn.icofun.common.governance.limit.CkTenantRateLimiter
import cn.icofun.common.web.advice.ResponseAdvice
import cn.icofun.common.web.exception.GlobalExceptionHandler
import cn.icofun.common.web.filter.SaaSTraceFilter
import cn.icofun.common.web.interceptor.CkTenantRateLimitInterceptor
import cn.icofun.common.web.interceptor.SaaSContextInterceptor
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.Ordered
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import tools.jackson.databind.ObjectMapper

@AutoConfiguration(after = [JacksonAutoConfiguration::class])
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import(GlobalExceptionHandler::class, ResponseAdvice::class)
class CkWebAutoConfiguration : WebMvcConfigurer {

    @Autowired(required = false)
    private var rateLimiter: CkTenantRateLimiter? = null

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    @Bean
    @ConditionalOnBean(CkTenantRateLimiter::class) // 🛡️ 只有当容器里有限流执行器时，才创建拦截器
    fun ckTenantRateLimitInterceptor(): CkTenantRateLimitInterceptor {
        return CkTenantRateLimitInterceptor(rateLimiter!!, objectMapper)
    }

    @Bean
    fun saasContextInterceptor(): SaaSContextInterceptor = SaaSContextInterceptor()


    override fun addInterceptors(registry: InterceptorRegistry) {
        if (rateLimiter != null) {
            registry.addInterceptor(ckTenantRateLimitInterceptor())
                .addPathPatterns("/**")
                .excludePathPatterns("/actuator/**", "/error", "/v3/api-docs/**", "/swagger-ui/**")
                .order(Ordered.HIGHEST_PRECEDENCE + 1)
        }

        // 🌟 优先级 2: 上下文拦截器 (处理多语言和耗时统计)
        registry.addInterceptor(SaaSContextInterceptor())
            .addPathPatterns("/**")
            .order(Ordered.HIGHEST_PRECEDENCE + 2)
    }

    /**
     * 1. 注册 SaaS 链路追踪过滤器
     * 设置为最高优先级，确保它在业务逻辑执行前就拿到上下文
     */
    @Bean
    fun saaSTraceFilterRegistration(): FilterRegistrationBean<SaaSTraceFilter> {
        return FilterRegistrationBean(SaaSTraceFilter()).apply {
            addUrlPatterns("/*")
            order = Ordered.HIGHEST_PRECEDENCE
        }
    }
}
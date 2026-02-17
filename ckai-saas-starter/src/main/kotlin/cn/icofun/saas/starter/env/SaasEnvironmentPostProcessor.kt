package cn.icofun.saas.starter.env

import org.springframework.boot.EnvironmentPostProcessor
import org.springframework.boot.SpringApplication
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource
import java.util.*

/**
 * 自动注入 SaaS 平台的默认配置
 * 这样业务服务的 application.yml 可以非常干净
 */
class SaasEnvironmentPostProcessor : EnvironmentPostProcessor {
    override fun postProcessEnvironment(environment: ConfigurableEnvironment, application: SpringApplication) {
        val defaults = Properties()

        // 🌟 默认开启虚拟线程
        defaults["spring.threads.virtual.enabled"] = "true"

        // 🌟 默认日志格式 (带 TraceId)
        defaults["logging.pattern.console"] =
            "%clr(%d{HH:mm:ss.SSS}){faint} %clr(\${LOG_LEVEL_PATTERN:-%5p}) %clr(\${PID:- }){magenta} %clr(---){faint} %clr([%15.15t]){faint} %clr(%-40.40logger{39}){cyan} %clr(:){faint} %clr([%X{traceId}]){yellow} %m%n\${LOG_EXCEPTION_CONVERSION_WORD:-%wEx}"

        // 🌟 允许 Bean 覆盖 (为了 HyperMessageSource)
        defaults["spring.main.allow-bean-definition-overriding"] = "true"

        val propertySource = MapPropertySource("ckai-saas-defaults", defaults as Map<String, Any>)
        // 放在最后，保证用户在 application.yml 里定义的配置优先级更高
        environment.propertySources.addLast(propertySource)
    }
}
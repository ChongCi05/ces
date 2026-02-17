package cn.icofun.common.feign.config

import cn.icofun.common.core.context.CkContext
import cn.icofun.common.core.model.constants.GatewayConstants
import feign.Logger
import feign.RequestInterceptor
import feign.Retryer
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.concurrent.TimeUnit

@AutoConfiguration
@ConditionalOnClass(RequestInterceptor::class)
class CkFeignConfig {
    private val log = LoggerFactory.getLogger(javaClass)

    @Bean
    fun requestInterceptor(): RequestInterceptor {
        return RequestInterceptor { template ->
            val context = CkContext.get()
            template.header(GatewayConstants.Http.Header.TENANT_ID, context.tenantId)
            template.header(GatewayConstants.Http.Header.TRACE_ID, context.traceId)

            context.userId?.let { template.header(GatewayConstants.Http.Header.USER_ID, it) }
            context.userName?.let { template.header(GatewayConstants.Http.Header.USER_NAME, it) }
            context.locale?.let { template.header(GatewayConstants.Http.Header.LOCALE, it) }
            context.grayVersion?.let { template.header(GatewayConstants.Http.Header.GRAY_VERSION, it) }
            context.appInfo?.let { template.header(GatewayConstants.Http.Header.APP_INFO, it) }

            log.debug("🚀 [Feign] Context Injected: Tenant={}, Trace={}", context.tenantId, context.traceId)
        }
    }

    @Bean
    fun feignRetryer(): Retryer = Retryer.Default(100, TimeUnit.SECONDS.toMillis(1),3)

    @Bean
    fun feignLoggerLevel(): Logger.Level = if (log.isDebugEnabled) Logger.Level.FULL else Logger.Level.BASIC
}
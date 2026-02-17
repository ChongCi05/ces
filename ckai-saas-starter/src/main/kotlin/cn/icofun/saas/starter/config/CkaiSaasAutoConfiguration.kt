package cn.icofun.saas.starter.config

import cn.icofun.common.core.i18n.CkI18nProperties
import cn.icofun.common.core.listener.CkDataBus
import cn.icofun.common.core.props.SaaSProperties
import cn.icofun.common.core.provider.MonitorProvider
import cn.icofun.common.governance.config.CkResilienceProperties
import cn.icofun.common.mybatis.config.MyBatisPlusConfig
import cn.icofun.common.redis.config.CkRedisAutoConfiguration
import cn.icofun.common.rule.config.CkRuleProperties
import cn.icofun.common.web.config.CkWebAutoConfiguration
import cn.icofun.saas.starter.i18n.HyperMessageSource
import cn.icofun.saas.starter.monitor.DefaultMonitorProvider
import cn.icofun.saas.starter.nacos.NacosUniversalBridge
import cn.icofun.starter.security.config.JwtProperties
import com.alibaba.cloud.nacos.NacosConfigManager
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.MessageSource
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import tools.jackson.databind.ObjectMapper

@AutoConfiguration
@EnableConfigurationProperties(
    CkRuleProperties::class,
    CkI18nProperties::class,
    CkResilienceProperties::class,
    SaaSProperties::class,
    JwtProperties::class
)
@Import(
    CkWebAutoConfiguration::class,
    MyBatisPlusConfig::class,
    CkRedisAutoConfiguration::class
)
class CkaiSaasAutoConfiguration {

    /**
     * 1. 注册 Nacos 通用桥接器
     * (假设这个类负责将 gray-version 等元数据自动写入 Nacos 注册表)
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(NacosConfigManager::class)
    @ConditionalOnProperty(
        prefix = "ckai.nacos.bridge",
        name = ["enabled"],
        havingValue = "true",
        matchIfMissing = true
    )
    fun nacosUniversalBridge(
        nacosConfigManager: NacosConfigManager,     // Nacos 原生服务，由 Nacos Starter 自动提供
        dataBus: CkDataBus,               // ckai-common-core 提供的事件总线
        ruleProperties: CkRuleProperties, // 规则引擎配置
        i18nProperties: CkI18nProperties,  // 国际化配置
        jwtProperties: JwtProperties,
        saasProperties: SaaSProperties,
        resilienceProperties: CkResilienceProperties
    ): NacosUniversalBridge {
        return NacosUniversalBridge(
            dataBus = dataBus,
            ruleProperties = ruleProperties,
            i18nProperties = i18nProperties,
            resilienceProperties = resilienceProperties,
            saasProperties = saasProperties,
            jwtProperties = jwtProperties,
            nacosConfigManager = nacosConfigManager,
        )
    }

    /**
     * 2. 注册默认监控实现 (兜底)
     * 如果业务方没有实现 MonitorProvider，就用这个默认的
     */
    @Bean
    @ConditionalOnMissingBean(MonitorProvider::class)
    fun defaultMonitorProvider(
        objectMapper: ObjectMapper,
    ): MonitorProvider {
        return DefaultMonitorProvider(
            objectMapper = objectMapper
        )
    }

    /**
     * 3. 增强版 I18n 消息源
     * (支持从 Nacos 动态读取国际化配置，替换 Spring 默认的)
     */
    @Bean("messageSource")
    @Primary
    @ConditionalOnProperty(prefix = "ckai.i18n", name = ["enabled"], havingValue = "true", matchIfMissing = true)
    fun hyperMessageSource(
        properties: CkI18nProperties,
        publisher: ApplicationEventPublisher
    ): MessageSource {
        return HyperMessageSource(
            properties = properties,
            publisher = publisher
        )
    }
}
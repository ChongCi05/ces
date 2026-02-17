package cn.icofun.common.rule.config

import cn.icofun.common.core.listener.CkDataBus
import cn.icofun.common.rule.engine.CkRuleEngine
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean

@AutoConfiguration
@EnableConfigurationProperties(CkRuleProperties::class)
@ConditionalOnProperty(prefix = "ckai.rule", name = ["enable"], matchIfMissing = true)
class CkRuleAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    fun ckRuleEngine(properties: CkRuleProperties, dataBus: CkDataBus): CkRuleEngine {
        return CkRuleEngine(properties, dataBus)
    }
}
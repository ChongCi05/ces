package cn.icofun.saas.starter.nacos

import cn.icofun.common.core.i18n.CkI18nProperties
import cn.icofun.common.core.listener.CkDataBus
import cn.icofun.common.core.props.SaaSProperties
import cn.icofun.common.governance.config.CkResilienceProperties
import cn.icofun.common.rule.config.CkRuleProperties
import cn.icofun.starter.security.config.JwtProperties
import com.alibaba.cloud.nacos.NacosConfigManager
import com.alibaba.nacos.api.config.listener.Listener
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.SmartInitializingSingleton
import org.springframework.stereotype.Component
import java.util.concurrent.Executor

@Component
class NacosUniversalBridge(
    private val nacosConfigManager: NacosConfigManager,
    private val dataBus: CkDataBus,
    private val ruleProperties: CkRuleProperties,
    private val i18nProperties: CkI18nProperties,
    private val resilienceProperties: CkResilienceProperties,
    private val saasProperties: SaaSProperties,
    private val jwtProperties: JwtProperties
) : SmartInitializingSingleton {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 当所有 Bean 初始化完成后，自动开启核心模块的配置监听
     */
    override fun afterSingletonsInstantiated() {
        log.info("CKAI Nacos 桥接器启动，开始订阅核心配置...")

        // 1. 自动桥接规则引擎配置
        if (ruleProperties.enable) {
            bridge(ruleProperties.dataId)
        }

        // 2. 自动桥接国际化配置
        if (i18nProperties.enable) {
            bridge(i18nProperties.dataId)
        }

        if (resilienceProperties.enabled) {
            bridge(resilienceProperties.dataId)
        }

        if (saasProperties.enable) {
            bridge(saasProperties.dataId)
        }

        if (jwtProperties.enable) {
            bridge(jwtProperties.dataId)
        }


    }

    /**
     * 订阅一个 Nacos 配置并将其桥接到 SDK 的总线上
     */
    fun bridge(dataId: String, group: String = "DEFAULT_GROUP") {
        try {
            val configService = nacosConfigManager.configService

            val content = configService.getConfig(dataId, group, 3000)
            if (!content.isNullOrBlank()) {
                log.info("✅ [Nacos] 加载初始配置: $dataId")
                dataBus.publish(dataId, content)
            } else {
                log.warn("⚠️ [Nacos] 初始配置为空或未找到: $dataId")
            }

            configService.addListener(dataId, group, object : Listener {
                override fun getExecutor(): Executor? = null // 使用 Nacos 默认执行器

                override fun receiveConfigInfo(configInfo: String?) {
                    if (configInfo.isNullOrBlank()) {
                        log.warn("Nacos 推送了空配置 [DataId: $dataId]，已忽略")
                        return
                    }
                    log.info("Nacos 配置变更推送成功 [DataId: $dataId]")
                    dataBus.publish(dataId, configInfo)
                }
            })
            log.info("已建立 Nacos 订阅通道: $dataId")
        } catch (e: Exception) {
            log.error("建立 Nacos 订阅通道失败: $dataId", e)
        }

    }
}
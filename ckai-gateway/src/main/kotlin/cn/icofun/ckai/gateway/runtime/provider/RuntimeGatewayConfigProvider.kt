package cn.icofun.ckai.gateway.runtime.provider

import cn.icofun.ckai.api.model.dto.monitor.DlpRuleDto
import cn.icofun.ckai.api.model.dto.monitor.SecurityRuleDto
import cn.icofun.ckai.api.model.dto.monitor.WafRuleDto
import cn.icofun.ckai.common.monitor.GatewayConfigProvider
import com.alibaba.cloud.nacos.NacosConfigManager
import com.alibaba.nacos.api.config.listener.Listener
import jakarta.annotation.PostConstruct
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference

@Service
class RuntimeGatewayConfigProvider(
    private val nacosConfigManager: NacosConfigManager,
    private val objectMapper: ObjectMapper
) : GatewayConfigProvider {

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val GROUP = "DEFAULT_GROUP"

    private val ipBlacklist = AtomicReference<Set<String>>(emptySet())
    private val jwtWhitelist = AtomicReference<List<String>>(emptyList())
    private val signWhitelist = AtomicReference<List<String>>(emptyList())
    private val appSecrets = AtomicReference<Map<String, String>>(emptyMap())

    private val ipAccessRule = AtomicReference<String>("")
    private val authWhitelistScript = AtomicReference<String>("")
    private val signSkipRule = AtomicReference<String>("")

    private val dlpRules = AtomicReference<List<DlpRuleDto>>(emptyList())
    private val wafRules = AtomicReference<List<WafRuleDto>>(emptyList())
    private val securityRules = AtomicReference<List<SecurityRuleDto>>(emptyList())

    private val maskFieldCache = AtomicReference<List<String>>(emptyList())
    private val maskRuleCache = AtomicReference<Map<String, String>>(emptyMap())
    private val projectionFieldCache = AtomicReference<List<String>>(emptyList())
    private val limitRuleCache = AtomicReference<Map<String, Int>>(emptyMap())

    @PostConstruct
    fun init() {
        logger.info("🚀 [GatewayProvider] Starting Nacos config listeners...")

        // 1. 安全配置 (IP黑名单, 白名单, AppSecret)
        subscribeConfig("gateway-security.json") { updateSecurityConfig(it) }

        // 2. WAF 规则
        subscribeConfig("gateway-waf.json") { updateWafRules(it) }

        // 3. DLP (脱敏) 规则 - 这里主要指正则替换规则
        subscribeConfig("gateway-dlp.json") { updateDlpRules(it) }

        // 4. 🔥 五合一通用规则 (字段脱敏、字段瘦身、限流阈值)
        subscribeConfig("gateway-rules.json") { updateUnifiedRules(it) }
    }

    // ================= Implementation =================

    override suspend fun isIpBlacklisted(ip: String): Boolean {
        return ipBlacklist.get().contains(ip)
    }

    override suspend fun getJwtWhitelist(): List<String> {
        return jwtWhitelist.get()
    }

    override suspend fun getSignWhitelist(): List<String> {
        return signWhitelist.get()
    }

    override suspend fun getAppSecret(appId: String): String {
        return appSecrets.get()[appId] ?: ""
    }

    override suspend fun getIpAccessRule(): String? {
        return ipAccessRule.get().ifBlank { null }
    }

    override suspend fun getAuthWhitelistScript(): String? {
        return authWhitelistScript.get().ifBlank { null }
    }

    override suspend fun getSignSkipRule(): String? {
        return signSkipRule.get().ifBlank { null }
    }

    override fun getDlpRules(): Flow<DlpRuleDto> {
        return dlpRules.get().asFlow()
    }

    override fun getWafRules(): Flow<WafRuleDto> {
        return wafRules.get().asFlow()
    }

    override fun getSecurityRules(): Flow<SecurityRuleDto> {
        return securityRules.get().asFlow()
    }

    override suspend fun getMaskRules(): Map<String, String> {
        return maskRuleCache.get()
    }

    override suspend fun getMaskFieldNames(): List<String> {
        return maskFieldCache.get()
    }

    override suspend fun getProjectionFields(): List<String> {
        return projectionFieldCache.get()
    }

    override suspend fun getLimitThreshold(type: String, value: String): Int {
        val key = "$type:$value"
        return limitRuleCache.get()[key] ?: -1
    }

    private fun subscribeConfig(dataId: String, callBack: (String) -> Unit) {
        val configService = nacosConfigManager.configService

        try {
            val content = configService.getConfig(dataId, GROUP, 5000)
            if (!content.isNullOrBlank()) {
                callBack(content)
            } else {
                logger.warn("⚠️ [Nacos] Config is empty: $dataId")
            }

            configService.addListener(dataId, GROUP, object : Listener {
                override fun getExecutor(): Executor? = null
                override fun receiveConfigInfo(configInfo: String) {
                    logger.info("🔄 [Nacos] Config Synced: {} | Action: UPDATE", dataId)
                    try {
                        callBack(configInfo)
                    } catch (e: Exception) {
                        logger.error("❌ [Nacos] Sync Failed: {} | Error: {}", dataId, e.message)
                    }
                }
            })
        } catch (e: Exception) {
            logger.error("🚨 [Nacos] Failed to subscribe: $dataId", e)
        }
    }

    private fun updateSecurityConfig(json: String) {
        runCatching {
            val root = objectMapper.readTree(json)

            val ips = root.get("ipBlacklist")?.map { it.asString() }?.toSet() ?: emptySet()
            ipBlacklist.set(ips)

            val jwts = root.get("jwtWhitelist")?.map { it.asString() } ?: emptyList()
            jwtWhitelist.set(jwts)

            val signs = root.get("signWhitelist")?.map { it.asString() } ?: emptyList()
            signWhitelist.set(signs)

            val ipRule = root.get("ipAccessRule")?.asString() ?: ""
            ipAccessRule.set(ipRule)

            val authScript = root.get("authWhitelistScript")?.asString() ?: ""
            authWhitelistScript.set(authScript)

            val signScript = root.get("signSkipRule")?.asString() ?: ""
            signSkipRule.set(signScript)


            val secretsNode = root.get("appSecrets")
            if (secretsNode != null && secretsNode.isObject) {
                val secretMap = mutableMapOf<String, String>()
                secretsNode.properties().forEach { entry -> secretMap[entry.key] = entry.value.asString() }
                appSecrets.set(secretMap)
            }

            if (root.has("rules")) {
                val rulesNode = root.get("rules")
                val rules: List<SecurityRuleDto> =
                    objectMapper.convertValue(
                        rulesNode,
                        object : TypeReference<List<SecurityRuleDto>>() {})
                securityRules.set(rules)
                logger.info("✅ Rules updated. Count: ${rules.size}")
            }
            logger.info("✅ Security config updated. IP Block: ${ips.size}")
        }.onFailure { logger.error("Parse Security Config Failed", it) }
    }

    private fun updateWafRules(json: String) {
        runCatching {
            val rules = objectMapper.readValue(json, object : TypeReference<List<WafRuleDto>>() {})
            wafRules.set(rules)
            logger.info("✅ WAF rules updated. Count: ${rules.size}")
        }
    }

    private fun updateDlpRules(json: String) {
        runCatching {
            val rules = objectMapper.readValue(json, object : TypeReference<List<DlpRuleDto>>() {})
            dlpRules.set(rules)
            logger.info("✅ DLP rules updated. Count: ${rules.size}")
        }
    }

    private fun updateUnifiedRules(json: String) {
        runCatching {
            val root = objectMapper.readTree(json)

            val maskRulesNode = root.at("/transform/maskRules")
            if (maskRulesNode.isObject) {
                val rulesMap = mutableMapOf<String, String>()
                maskRulesNode.properties().forEach { rulesMap[it.key] = it.value.asString() }
                maskRuleCache.set(rulesMap)
            }

            // 1. 提取 Mask Fields
            val masks = root.at("/transform/maskFields")
            if (!masks.isMissingNode) {
                maskFieldCache.set(masks.map { it.asString() })
            }

            // 2. 提取 Projection Fields
            val projections = root.at("/transform/projectionFields")
            if (!projections.isMissingNode) {
                projectionFieldCache.set(projections.map { it.asString() })
            }

            // 3. 提取 Limits (转为 Map)
            val limitNode = root.get("limits")
            if (limitNode != null && limitNode.isObject) {
                val newMap = mutableMapOf<String, Int>()
                limitNode.properties().forEach { entry ->
                    newMap[entry.key] = entry.value.asInt()
                }
                limitRuleCache.set(newMap)
            }
            logger.info("✅ Unified rules updated. Mask: ${maskFieldCache.get().size}, LimitKeys: ${limitRuleCache.get().size}")
        }.onFailure { logger.error("Parse Unified Rules Failed", it) }
    }
}
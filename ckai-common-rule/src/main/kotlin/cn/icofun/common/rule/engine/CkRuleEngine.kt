package cn.icofun.common.rule.engine

import cn.icofun.common.core.context.CkContext
import cn.icofun.common.core.listener.CkDataBus
import cn.icofun.common.rule.config.CkRuleProperties
import cn.icofun.common.rule.model.RuleDecision
import com.googlecode.aviator.AviatorEvaluator
import com.googlecode.aviator.AviatorEvaluatorInstance
import com.googlecode.aviator.Options
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * P2-2: 动态规则引擎 (基于 Google Aviator)
 * 核心能力: 将字符串脚本 -> 编译为字节码 -> 高性能执行
 */
@Component
class CkRuleEngine(
    properties: CkRuleProperties,
    dataBus: CkDataBus
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val engine: AviatorEvaluatorInstance = AviatorEvaluator.newInstance()

    init {
        engine.setOption(Options.OPTIMIZE_LEVEL, AviatorEvaluator.COMPILE)
        engine.useLRUExpressionCache(properties.cacheSize)

        dataBus.register<String>(properties.dataId) { dataId, _ ->
            AviatorEvaluator.getInstance().clearExpressionCache()
            log.info("规则引擎缓存已根据 $dataId 自动刷新 (Aviator 字节码缓存已清空)")
        }

        AviatorEvaluator.getInstance().useLRUExpressionCache(properties.cacheSize)
        AviatorEvaluator.setOption(Options.OPTIMIZE_LEVEL, AviatorEvaluator.COMPILE)
        log.info("CkRuleEngine 初始化完成，表达式缓存大小: ${properties.cacheSize}")

    }

    /**
     * 执行规则 (简单版)
     * @param scriptId 规则的唯一ID (用于缓存 Key，推荐使用 Nacos Config ID)
     * @param script   规则脚本内容 (例如: "age > 18 && count < 5")
     * @param facts    事实数据 (参数)
     * @return 执行结果 (可能是 Boolean, String, Long 等)
     */
    fun execute(scriptId: String, script: String, facts: Map<String, Any>): Any? {
        val env = mutableMapOf<String, Any?>()

        // 注入外部事实数据
        facts.let { env.putAll(it) }


        with(CkContext) {
            env["tenantId"] = getTenantId()
            env["userId"] = getUserId()
            env["traceId"] = getTraceId()
        }

        return try {
            // 3. 编译并执行 (启用三级缓存：源码缓存 -> 字节码缓存 -> 实例缓存)
            val compiledExp = AviatorEvaluator.compile(scriptId, script, true)
            compiledExp.execute(env)
        } catch (e: Exception) {
            log.error(
                "规则执行失败 [ScriptID: {}] [Content: {}] [TraceId: {}]",
                scriptId, script, CkContext.getTraceId(), e
            )
            null
        }
    }

    /**
     * 🌟 优化 3：增加决策执行方法
     * 脚本示例: "if(age < 18) { return 'REJECT'; } else { return 'PASS'; }"
     */
    fun executeDecision(scriptId: String, script: String, facts: Map<String, Any> = emptyMap()): RuleDecision {
        val result = execute(scriptId, script, facts)?.toString()

        return RuleDecision.entries.find { it.code == result } ?: RuleDecision.REJECT
    }

    /**
     * 执行布尔规则 (最常用场景)
     * 示例脚本: "tenantId == 'T001' && userGroup == 'VIP'"
     */
    fun executeBool(scriptId: String, script: String, facts: Map<String, Any>? = null): Boolean {
        val result = facts?.let { execute(scriptId, script, it) }
        return result as? Boolean ?: false
    }
}
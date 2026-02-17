package cn.icofun.ckai.gateway.utils

import cn.icofun.ckai.common.utils.IpUtils
import com.github.benmanes.caffeine.cache.Caffeine
import com.googlecode.aviator.AviatorEvaluator
import com.googlecode.aviator.Expression
import com.googlecode.aviator.Feature
import com.googlecode.aviator.Options
import com.googlecode.aviator.runtime.function.AbstractFunction
import com.googlecode.aviator.runtime.type.AviatorBoolean
import com.googlecode.aviator.runtime.type.AviatorObject
import com.googlecode.aviator.runtime.type.AviatorString
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

@Component
class CkExpressionEvaluator {
    private val logger = LoggerFactory.getLogger(javaClass)

    private val expressionCache = Caffeine.newBuilder()
        .maximumSize(1000)
        .expireAfterWrite(1, TimeUnit.HOURS)
        .build<String, Expression>()

    private val patternCache = Caffeine.newBuilder()
        .maximumSize(2000)
        .expireAfterWrite(2, TimeUnit.HOURS)
        .build<String, Pattern>()

    @PostConstruct
    fun init() {
        val instance = AviatorEvaluator.getInstance()
        instance.setOption(Options.OPTIMIZE_LEVEL, AviatorEvaluator.COMPILE)
        instance.setOption(Options.EVAL_TIMEOUT_MS, 100L)

        val safeFeatures = Feature.asSet(
            Feature.Assignment,          // 允许变量赋值
            Feature.StringInterpolation,   // 字符串插值
            Feature.Lambda,              // 允许 Lambda (BFF 并行处理常用)
            Feature.Fn,                  // 允许内部函数调用
            Feature.InternalVars         // 允许内部变量
        )

        instance.setOption(Options.FEATURE_SET, safeFeatures)


        instance.addFunction(object : AbstractFunction() {
            override fun getName() = "ip_match"
            override fun call(env: Map<String, Any>, arg1: AviatorObject, arg2: AviatorObject): AviatorObject {
                val ip = arg1.getValue(env).toString()
                val cidr = arg2.getValue(env).toString()
                return AviatorBoolean.valueOf(IpUtils.isInRange(ip, cidr)) // 需配合 IpUtils
            }
        })

        instance.addFunction(object : AbstractFunction() {
            override fun getName() = "reg_replace"
            override fun call(
                env: Map<String, Any>,
                arg1: AviatorObject,
                arg2: AviatorObject,
                arg3: AviatorObject
            ): AviatorObject {
                val target = arg1.getValue(env).toString()
                val regexStr = arg2.getValue(env).toString()
                val replacement = arg3.getValue(env).toString()

                val pattern = patternCache.get(regexStr) { Pattern.compile(it) }
                val matcher = pattern.matcher(target)

                return AviatorString(matcher.replaceAll(replacement))
            }
        })



        logger.info("✅ Ckai Aviator 增强引擎初始化成功 (含 IP 匹配扩展 & 1K 规则限流)")
    }

    /**
     * 执行逻辑判定 (返回 Boolean)
     * 常用于 WAF 拦截 (if expression then block) 或灰度路由
     */
    fun judge(expressionStr: String, env: Map<String, Any>): Boolean {
        if (expressionStr.isBlank()) return true
        return try {
            getCompiledExpression(expressionStr).execute(env) as? Boolean ?: false
        } catch (e: Exception) {
            logger.error("❌ 动态表达式执行失败 | 表达式: {} | 错误: {}", expressionStr, e.message)
            // 生产环境下：安全逻辑建议默认拦截 (false)，业务逻辑建议默认放行
            false
        }
    }

    /**
     * 执行通用计算 (返回 Any)
     */
    fun execute(expressionStr: String, env: Map<String, Any>): Any? {
        return try {
            getCompiledExpression(expressionStr).execute(env)
        } catch (e: Exception) {
            logger.error("❌ 动态表达式执行报错: {}", e.message)
            null
        }
    }

    /**
     * 获取预编译后的表达式实例 (核心优化点)
     */
    private fun getCompiledExpression(expressionStr: String): Expression {
        return expressionCache.get(expressionStr) {
            AviatorEvaluator.getInstance().compile(it, true)
        }
    }

    /**
     * 当管理后台修改规则后，可手动清理缓存
     */
    fun clearCache() {
        expressionCache.invalidateAll()
        logger.info("♻️ 已清空表达式引擎缓存")
    }
}
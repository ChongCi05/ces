package cn.icofun.saas.starter.i18n

import cn.icofun.common.core.context.CkContext
import cn.icofun.common.core.i18n.CkI18nProperties
import cn.icofun.common.core.i18n.I18nMissingKeyEvent
import com.github.benmanes.caffeine.cache.Caffeine
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.support.AbstractMessageSource
import java.text.MessageFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap

open class HyperMessageSource(
    private val properties: CkI18nProperties,
    private val publisher: ApplicationEventPublisher
) : AbstractMessageSource() {
    private val log = LoggerFactory.getLogger(javaClass)

    private val l1Cache = ConcurrentHashMap<Locale, Map<String, String>>()

    private val l0Cache = Caffeine.newBuilder()
        .maximumSize(properties.cacheSize.toLong())
        .build<String, MessageFormat>()

    override fun resolveCode(code: String, locale: Locale): MessageFormat? {
        val cacheKey = "$locale:$code"

        return l0Cache.get(cacheKey) { _ ->
            val msg = getMsgFromL1(code, locale)
            (if (msg == null) {
                handleMissingKey(code, locale)
            } else {
                MessageFormat(msg, locale)
            })!!
        }
    }

    /**
     * 从 L1 本地堆缓存读取
     */
    private fun getMsgFromL1(code: String?, locale: Locale?): String? {
        return l1Cache[locale]?.get(code) ?: l1Cache[Locale.US]?.get(code)
    }

    /**
     * 处理缺失键 (幽灵模式)
     */
    private fun handleMissingKey(code: String, locale: Locale): MessageFormat? {
        if (properties.ghostMode) {
            val traceId = CkContext.getTraceId()

            publisher.publishEvent(I18nMissingKeyEvent(this, code, locale, traceId))

            return MessageFormat("[$code]", locale)
        }
        return null
    }

    /**
     * 提供给外部 (如 Nacos 监听器) 刷新数据的方法
     * @param data 新的全量数据
     */
    fun refresh(data: MutableMap<Locale, MutableMap<String, String>>) {
        log.info("I18n 数据热更新开始，Locale 数量: {}", data.size)

        // 1. 更新 L1
        l1Cache.clear()
        l1Cache.putAll(data)

        l0Cache.invalidateAll()

        log.info("I18n 数据热更新完成")
    }
}
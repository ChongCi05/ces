package cn.icofun.common.web.interceptor

import cn.icofun.common.core.context.CkContext
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.web.servlet.HandlerInterceptor
import java.util.*

class SaaSContextInterceptor : HandlerInterceptor {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        private const val START_TIME_ATTR = "ckai_start_time"
        private val SLOW_THRESHOLD_MS = 1000.0
    }

    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        request.setAttribute(START_TIME_ATTR, System.nanoTime())

        val contextLocale = try { CkContext.get().locale } catch (_: Exception) { null }

        contextLocale?.takeIf { it.isNotBlank() } ?.let { localeTag->
            try {
                LocaleContextHolder.setLocale(Locale.forLanguageTag(localeTag))
            } catch (_: Exception) {
                LocaleContextHolder.setLocale(Locale.getDefault())
            }
        }
        return true
    }

    override fun afterCompletion(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
        ex: Exception?
    ) {
        val startTime = request.getAttribute(START_TIME_ATTR) as? Long
        if (startTime != null) {
            val durationMs = (System.nanoTime() - startTime) / 1_000_000.0

            val method = request.method
            val uri = request.requestURI
            // 打印耗时统计，自动带有 ScopedValue 中的 traceId (如果日志配置了 MDC)
            if (durationMs > SLOW_THRESHOLD_MS) {
                log.warn("⚠️ [Slow-Request] {} {} cost {} ms", method, uri, String.format("%.2f", durationMs))
            } else {
                log.info("Request Finished: [{} {}] -> {} ms", method, uri, String.format("%.2f", durationMs))
            }

        }
        LocaleContextHolder.resetLocaleContext()
    }
}
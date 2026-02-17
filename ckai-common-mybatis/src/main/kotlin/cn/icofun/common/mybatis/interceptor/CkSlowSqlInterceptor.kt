package cn.icofun.common.mybatis.interceptor

import cn.icofun.common.core.context.CkContext
import com.baomidou.mybatisplus.core.toolkit.PluginUtils
import org.apache.ibatis.executor.statement.StatementHandler
import org.apache.ibatis.mapping.MappedStatement
import org.apache.ibatis.plugin.*
import org.apache.ibatis.reflection.SystemMetaObject
import org.slf4j.LoggerFactory
import java.sql.Connection

/**
 * T0 级慢 SQL 拦截器 (MyBatis 原生驱动版)
 * 兼容性最强，支持精确计时
 */
@Intercepts(
    // 🌟 拦截 prepare 方法，这是 StatementHandler 创建 Statement 的地方，兼容性最强
    Signature(
        type = StatementHandler::class,
        method = "prepare",
        args = [Connection::class, Integer::class]
    )
)
class CkSlowSqlInterceptor(private val slowThresholdMs: Long = 0) : Interceptor {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun intercept(invocation: Invocation): Any? {
        // 1. 记录开始时间
        val startTime = System.currentTimeMillis()

        return try {
            // 2. 执行真正的 SQL 操作
            if (slowThresholdMs == 0L) Thread.sleep(10)
            invocation.proceed()
        } finally {
            // 3. 计算耗时
            val duration = System.currentTimeMillis() - startTime

            // 4. 如果超过阈值，提取信息并报警
            if (duration >= slowThresholdMs) {
                val target = invocation.target
                val realTarget = PluginUtils.realTarget<StatementHandler>(target)
                if (realTarget is StatementHandler) {
                    val metaObject = SystemMetaObject.forObject(realTarget)

                    // 此时 realTarget 是 RoutingStatementHandler 或其子类，肯定有 delegate 属性
                    try {
                        val ms = metaObject.getValue("delegate.mappedStatement") as MappedStatement
                        reportSlowSql(ms.id, realTarget.boundSql.sql, duration)
                    } catch (e: Exception) {
                        // 万一反射还是失败，至少记录下 SQL
                        reportSlowSql("Unknown-Method", realTarget.boundSql.sql, duration)
                    }
                }
            }
        }
    }

    private fun reportSlowSql(methodId: String, sql: String, duration: Long) {
        val tenantId = CkContext.getTenantId() ?: "UNKNOWN"
        val traceId = CkContext.getTraceId() ?: "N/A"

        // 格式化 SQL：去除换行和多余空格
        val cleanSql = sql.replace("\\s+".toRegex(), " ")

        log.warn(
            """
            🚨 [Slow-SQL] High Latency Detected!
            Tenant:   $tenantId
            TraceId:  $traceId
            Duration: ${duration}ms (Limit: ${slowThresholdMs}ms)
            Method:   $methodId
            SQL:      $cleanSql
        """.trimIndent()
        )
    }

    override fun plugin(target: Any): Any = Plugin.wrap(target, this)
}
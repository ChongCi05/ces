package cn.icofun.common.mybatis.config

import cn.icofun.common.core.context.CkContext
import cn.icofun.common.core.props.SaaSProperties
import cn.icofun.common.mybatis.interceptor.CkSlowSqlInterceptor
import com.baomidou.mybatisplus.annotation.DbType
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor
import net.sf.jsqlparser.expression.Expression
import net.sf.jsqlparser.expression.StringValue
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import javax.sql.DataSource

@AutoConfiguration
@ConditionalOnClass(MybatisPlusInterceptor::class, DataSource::class)
class MyBatisPlusConfig {
    @Bean
    @ConditionalOnProperty(prefix = "ckai.saas", name = ["enable"], havingValue = "true", matchIfMissing = true)
    fun mybatisPlusInterceptor(props: SaaSProperties,slowSqlInterceptor: CkSlowSqlInterceptor): MybatisPlusInterceptor {
        return MybatisPlusInterceptor().apply {
            addInnerInterceptor(TenantLineInnerInterceptor(object : TenantLineHandler {
                override fun getTenantId(): Expression {
                    // 从 ScopedValue 获取，高性能且不可变
                    val tid = try {
                        CkContext.get().tenantId
                    } catch (_: Exception) {
                        "default"
                    }
                    return StringValue(tid)
                }

                override fun getTenantIdColumn() = "tenant_id"

                override fun ignoreTable(tableName: String): Boolean {
                    // 系统表及配置白名单过滤
                    val systemPrefixes = listOf("sys_tenant", "sys_dict", "sys_menu", "act_", "undo_log")
                    return systemPrefixes.any {
                        tableName.startsWith(
                            it,
                            ignoreCase = true
                        )
                    } || props.ignoreTables?.contains(tableName) == true
                }
            }))

            addInnerInterceptor(PaginationInnerInterceptor(DbType.MYSQL))
            addInnerInterceptor(OptimisticLockerInnerInterceptor())
        }
    }

    @Bean
    @ConditionalOnMissingBean
    fun ckSlowSqlInterceptor(): CkSlowSqlInterceptor {
        return CkSlowSqlInterceptor(slowThresholdMs = 0L)
    }
}
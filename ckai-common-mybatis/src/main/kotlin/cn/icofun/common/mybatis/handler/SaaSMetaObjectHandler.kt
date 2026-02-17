package cn.icofun.common.mybatis.handler

import cn.icofun.common.core.context.CkContext
import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler
import org.apache.ibatis.reflection.MetaObject
import org.springframework.stereotype.Component
import java.time.LocalDateTime

@Component
class SaaSMetaObjectHandler : MetaObjectHandler {
    override fun insertFill(metaObject: MetaObject) {
        val now = LocalDateTime.now()
        val context = try {
            CkContext.get()
        } catch (_: Exception) {
            null
        }
        // 1. 基础时间填充
        this.strictInsertFill(metaObject, "createTime", { now }, LocalDateTime::class.java)
        this.strictInsertFill(metaObject, "updateTime", { now }, LocalDateTime::class.java)

        context?.userId?.let { this.strictInsertFill(metaObject, "createBy", { it }, String::class.java) }
        context?.tenantId?.let { this.strictInsertFill(metaObject, "tenantId", { it }, String::class.java) }
    }

    override fun updateFill(metaObject: MetaObject?) {
        this.strictUpdateFill(metaObject, "updateTime", { LocalDateTime.now() }, LocalDateTime::class.java)

        CkContext.getUserId()?.let {
            this.strictUpdateFill(metaObject, "updateBy", { it }, String::class.java)
        }
    }
}
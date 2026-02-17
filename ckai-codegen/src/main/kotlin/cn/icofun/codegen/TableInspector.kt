package cn.icofun.codegen

import java.sql.DriverManager

/**
 * 🕵️‍♂️ 数据库侦测器
 * 用于查看当前数据库连接下，到底有哪些表存在。
 */
fun main() {
    // 1. 配置你的连接信息 (保持和你报错时用的一样)
    val url = "jdbc:mysql://localhost:3306/ckai_demo?useUnicode=true&characterEncoding=utf-8&useSSL=false&serverTimezone=Asia/Shanghai"
    val username = "root"
    val password = "root" // 替换为你的密码

    println("🔌 正在连接数据库: $url ...")

    try {
        val conn = DriverManager.getConnection(url, username, password)
        val metaData = conn.metaData

        // 获取所有表 (Types: TABLE, VIEW)
        val rs = metaData.getTables(null, null, "%", arrayOf("TABLE", "VIEW"))

        println("\n📋 --- 当前库中的表清单 (Start) ---")
        var count = 0
        var foundMyTables = false
        val myTables = setOf("ckai_global_account", "sys_tenant", "sys_tenant_member", "ckai_mfa_device")

        while (rs.next()) {
            val tableName = rs.getString("TABLE_NAME")
            val tableType = rs.getString("TABLE_TYPE")

            // 标记一下是否找到了我们的业务表
            val isMyTable = myTables.contains(tableName)
            if (isMyTable) foundMyTables = true

            val prefix = if (isMyTable) "✅ FOUND!!! -> " else "   "
            println("$prefix$tableName ($tableType)")
            count++
        }
        println("📋 --- 当前库中的表清单 (End) ---\n")

        println("📊 总共发现 $count 张表。")

        if (foundMyTables) {
            println("🎉 恭喜！在 sys 库里发现了业务表。代码生成器报错可能是因为表名大小写或缓存问题。")
        } else {
            println("❌ 警告：未在 sys 库中发现任何 CKAI 业务表！")
            println("💡 原因分析：sys 是 MySQL 自带的性能监控库，通常包含 'sys_config', 'metrics' 等系统视图。")
            println("🛠 建议方案：请务必执行我刚才提供的 'Phase 1.2 修正版' SQL，创建独立的 'ckai_platform' 库。")
        }

        conn.close()
    } catch (e: Exception) {
        println("💥 连接失败: ${e.message}")
        e.printStackTrace()
    }
}
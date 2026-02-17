package cn.icofun.codegen

import com.baomidou.mybatisplus.generator.FastAutoGenerator
import com.baomidou.mybatisplus.generator.config.OutputFile
import com.baomidou.mybatisplus.generator.config.rules.DateType
import com.baomidou.mybatisplus.generator.engine.FreemarkerTemplateEngine

/**
 * CKAI Auth Server 专用代码生成器 (Final Version)
 * Phase 1 最终交付物
 */
fun main() {
    // 1. 配置数据库连接
    val url = "jdbc:mysql://localhost:3306/ckai_demo?useUnicode=true&characterEncoding=utf-8&useSSL=false&serverTimezone=Asia/Shanghai"
    val username = "root"
    val password = "root" // ⚠️ 请替换为你的实际密码

    // 2. 路径配置 (已修正为 ckai-auth-server)
    val projectPath = System.getProperty("user.dir")
    val outputDir = "$projectPath/ckai-auth-server/src/main/kotlin"
    val mapperXmlDir = "$projectPath/ckai-auth-server/src/main/resources/mapper"

    println("🚀 准备生成代码...")
    println("📂 输出路径: $outputDir")

    FastAutoGenerator.create(url, username, password)
        // --- 全局配置 ---
        .globalConfig { builder ->
            builder.author("CkAI-Team")
                .enableKotlin()
                .dateType(DateType.TIME_PACK)
                .outputDir(outputDir)
                .disableOpenDir()
        }
        // --- 包配置 ---
        .packageConfig { builder ->
            builder.parent("cn.icofun.auth")
                .moduleName("server") // 包名: cn.icofun.auth.server
                .entity("domain.entity")
                .service("service")
                .serviceImpl("service.impl")
                .mapper("repository.mapper")
                .xml("mapper")
                .controller("controller")
                .pathInfo(mapOf(
                    OutputFile.xml to mapperXmlDir
                ))
        }
        // --- 策略配置 ---
        .strategyConfig { builder ->
            builder.addInclude(
                "ckai_global_account",
                "ckai_social_connection",
                "ckai_verify_log",
                "ckai_mfa_device",
                "sys_tenant_member",
                "sys_tenant"
            )
                .addTablePrefix("t_", "sys_", "ckai_")

                // 1. Entity 策略
                .entityBuilder()
                .enableFileOverride()
                .enableTableFieldAnnotation()
                .versionColumnName("version")
                .logicDeleteColumnName("is_deleted")
                .formatFileName("%s")

                // 2. Controller 策略
                .controllerBuilder()
                .enableFileOverride()
                .enableRestStyle()

                // 3. Mapper 策略
                .mapperBuilder()
                .enableFileOverride()
                .enableMapperAnnotation()
                .enableBaseResultMap()
                .enableBaseColumnList()

                // 4. Service 策略 (新增)
                .serviceBuilder()
                .enableFileOverride()
                .formatServiceFileName("I%sService") // 生成 IGlobalAccountService
                .formatServiceImplFileName("%sServiceImpl") // 生成 GlobalAccountServiceImpl
        }
        .templateEngine(FreemarkerTemplateEngine())
        .execute()

    println("✅ Phase 1 完成！核心 CRUD 代码已生成。")
}
package cn.icofun.codegen

import cn.icofun.common.mybatis.config.MyBatisPlusConfig
import org.mybatis.spring.annotation.MapperScan
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.context.annotation.Import

@SpringBootApplication
@Import(MyBatisPlusConfig::class)
@MapperScan("cn.icofun.codegen.demo.mapper")
class MyTestApplication {
}
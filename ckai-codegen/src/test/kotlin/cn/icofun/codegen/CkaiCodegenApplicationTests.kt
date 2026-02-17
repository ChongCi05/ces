package cn.icofun.codegen

import cn.icofun.codegen.demo.entity.TUser
import cn.icofun.codegen.demo.service.ITUserService
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.annotation.Transactional

@SpringBootTest(classes = [MyTestApplication::class]) // 显式指定一个启动配置
@Transactional // 测试完成后自动回滚，不污染数据库

class TUserServiceTest {

    @Autowired
    private lateinit var userService: ITUserService

    @Test
    fun `测试插入与查询`() {
        val user = TUser().apply {
            username = "JUnitTest"
            password = "password"
            email = "test@ckai.com"
        }
        val isSuccess = userService.save(user)
        assertTrue(isSuccess)
        assertNotNull(user.id)

        // 验证查询
        val found = userService.getById(user.id)
        assertEquals("JUnitTest", found.username)
    }

    @Test
    fun `测试逻辑删除`() {
        // 1. 插入数据
        val user = TUser().apply { username = "DeleteMe" }
        userService.save(user)
        val id = user.id

        // 2. 执行删除
        userService.removeById(id)

        // 3. 验证：数据库里字段变为 1，但 Service 层查不到
        val found = userService.getById(id)
        assertNull(found, "逻辑删除后应该查询不到")
    }

    @Test
    fun `测试乐观锁`() {
        // 1. 准备数据，初始 version 为 1
        val user = TUser().apply { username = "VersionUser" }
        userService.save(user)
        val id = user.id!!

        // 2. 取出两个副本
        val user1 = userService.getById(id)
        val user2 = userService.getById(id)

        val originalVersion = user1.version!! // 应该是 1

        // 3. user1 先更新成功
        user1.username = "Update1"
        userService.updateById(user1)
        // 执行后，数据库 version 变 2，且 user1.version 也会被 MP 自动改为 2

        // 4. user2 尝试更新
        // 🌟 核心点：确保 user2 持有的还是旧版本号 originalVersion (1)
        user2.username = "Update2"
        user2.version = originalVersion // 强制设回 1，模拟它还没看到 user1 的修改

        val result = userService.updateById(user2)

        // 5. 验证结果
        // 此时 SQL 会执行: UPDATE ... SET version=2 WHERE id=? AND version=1
        // 但数据库里已经是 2 了，所以受影响行数为 0，result 为 false (或者通过数据库值验证)

        val finalUser = userService.getById(id)
        assertEquals("Update1", finalUser.username, "数据库里的值应该是第一次更新的，第二次应该失败")
        assertEquals(originalVersion + 1, finalUser.version, "版本号应该只增长了一次")
    }
}
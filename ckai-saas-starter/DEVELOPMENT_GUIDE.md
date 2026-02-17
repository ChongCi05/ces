# 📏 Ckai Core Platform 开发规范手册

> **版本**：1.0\
> **发布级别**：集团统一技术标准\
> **最后更新**：2026-02-13\
> **适用范围**：所有基于 `ckai-saas-starter` 构建的业务微服务\
> **维护团队**：架构组
---

## 目录 (Table of Contents)

1. [🏗 工程结构与分层](#1--工程结构与分层)
2. [💻 Kotlin 编码规范](#2--kotlin-编码规范)
    - [2.1 基础原则](#21-基础原则)
    - [2.2 DTO 定义示例](#22-dto-定义示例)
3. [🛡️ 核心组件使用指南](#3--核心组件使用指南)
    - [3.1 统一响应与异常](#31-统一响应与异常)
    - [3.2 获取当前用户 (Context)](#32-获取当前用户-context)
    - [3.3 分布式锁 (Redis Lock)](#33-分布式锁-redis-lock)
    - [3.4 审计日志](#34-审计日志)
4. [⚙️ 配置管理规范 (Nacos)](#4--配置管理规范-nacos)
    - [4.1 配置文件加载](#41-配置文件加载-spring-boot-3x)
    - [4.2 动态热更新配置](#42-动态热更新配置)
5. [💾 数据库开发规范](#5--数据库开发规范)
6. [🛠️ 工具使用 (代码生成器)](#6--工具使用-代码生成器)
7. [📝 日志说明 ](#7-日志规范)

---
### 📌 规范强制等级说明
| 等级    | 含义         | 处理方式           |
| ----- | ---------- | -------------- |
| 🔴 P0 | 强制级（违反即驳回） | 代码 Review 必须拒绝 |
| 🟠 P1 | 重要级（必须整改）  | 需在当前迭代修复       |
| 🟡 P2 | 建议级（最佳实践）  | 推荐遵守           |

---

## 1. 🏗 工程结构与分层

微服务内部严格遵循 **MVC 三层架构**，禁止跨层调用。

| 层级      | 包名示例 (`cn.icofun.biz.xxx`) | 职责说明            | 规范要点                                   |
|:--------|:---------------------------|:----------------| :----------------------------------------- |
| **接入层** | `.controller`              | 参数校验、路由分发       | ❌ **禁止**包含复杂业务逻辑<br>✅ **必须**返回 `R<T>` 对象 |
| **业务层** | `.service`                 | 核心业务逻辑、事务控制     | ✅ 异常统一抛出 `BusinessException`<br>✅ 事务注解加在此层 |
| **数据层** | `.mapper`                  | 数据库交互 (MyBatis) | ❌ 禁止在代码中拼接 SQL，复杂查询请写 XML  |
| **实体层** | `.model.entity`            | 数据库表映射          | ✅ 使用 `data class`，必须继承 `BaseEntity` |
| **传输层** | `.model.dto`               | 前后端交互对象         | ❌ 禁止直接将 `Entity` 透传给前端，必须转换|

---

## 2. 💻 Kotlin 编码规范

### 2.1 基础原则

- **优先不可变**: 尽量使用 `val` 定义变量，仅在必须修改时使用 `var`。
- **空安全**: 严禁使用 `!!` 非空断言，请使用 `?.` 安全调用或 `?:` Elvis 操作符处理空值。
- **数据类**: DTO 和 Entity 必须使用 `data class`。

### 2.2 DTO 定义示例

使用 `JSR-303` 注解进行参数校验。

```kotlin
// ✅ 正确示范
data class CreateOrderReq(
    @field:NotBlank(message = "订单号不能为空")
    val orderNo: String,

    @field:Min(value = 1, message = "数量至少为1")
    val count: Int = 1 // 提供默认值
)
```

## 3. 🛡️ 核心组件使用指南

### 3.1 统一响应与异常

前端交互协议已锁定，后端只需关注业务数据。

- **成功响应**: 使用 `R.success(data)`
- **失败响应**: 不要手动返回 `R.failed()`，请直接抛出异常，框架会自动拦截并转换

```kotlin
@RestController
@RequestMapping("/order")
class OrderController(private val service: OrderService) {

    @GetMapping("/{id}")
    fun getInfo(@PathVariable id: Long): R<OrderVO> {
        // 业务层查不到数据会抛出异常，这里不需要 try-catch
        val data = service.getById(id)
        return R.success(data)
    }
}
```

### 异常抛出示范

```kotlin
// ❌ 错误：吞掉异常
try { ... } catch (e: Exception) { logger.error(e) }

// ✅ 正确：抛出业务异常 (配合 GlobalErrorCode)
if (inventory < req.count) {
    throw BusinessException(GlobalErrorCode.Stock.INSUFFICIENT)
}
```

### 3.2 获取当前用户 (Context)

网关已完成鉴权并将用户信息透传至 `Header`。严禁在 `Controller` 解析 `HttpServletRequest`。

请直接使用 `CkContext`：

```kotlin
fun createOrder() {
    // 🕵️ 获取当前登录用户 ID (Long)
    val userId = CkContext.getUserId()

    // 🏢 获取当前租户 ID
    val tenantId = CkContext.getTenantId()

    // 🔍 获取 TraceId (用于日志追踪)
    val traceId = CkContext.getTraceId()
}
```

### 3.3 分布式锁 (Redis Lock)

涉及资金、库存扣减、状态变更等并发敏感操作，必须加锁。

使用 `@CkLock` 注解，`Key` 支持 `SpEL` 表达式。

```kotlin
// 🔒 场景：防止同一个订单被重复支付
// key 解析后为: ckai:lock:pay:ORD20230101
@CkLock(key = "'pay:' + #orderId", waitTime = 3000, leaseTime = 10000)
fun payOrder(orderId: String) {
    // 业务逻辑...
    // 方法执行完自动释放锁
    // 若获取锁超时，抛出 BusinessException (code: SERVICE_BUSY)
}
```

### 3.4 审计日志

对于后台管理系统的增、删、改操作，必须添加 `@AuditLog` 注解，以便运维审计。

```kotlin
@AuditLog(module = "用户模块", action = "重置密码")
@PostMapping("/reset-pwd")
fun resetPassword(@RequestBody req: ResetPwdReq) { ... }
```

## 4. ⚙️ 配置管理规范 (Nacos)

### 4.1 配置文件加载 (Spring Boot 3.x)

- **废弃 Bootstrap**: 新服务不需要创建 `bootstrap.yaml`。
- **配置导入**: 请在 `src/main/resources/application.yml` 中使用 `config.import` 导入平台共享配置。

**标准模板**:

```yaml
spring:
  application:
    name: ckai-demo-service
  config:
    import:
      # 1. 导入平台标准配置 (Web, Redis, MyBatis, Security)
      - optional:nacos:ckai-platform-web.yaml
      - optional:nacos:ckai-platform-redis.yaml
      - optional:nacos:ckai-platform-mybatis.yaml
      # 2. 导入应用私有配置 (优先级更高)
      - optional:nacos:${spring.application.name}-${spring.profiles.active}.yaml
```

### 4.2 动态热更新配置

如果你的业务需要动态开关（例如：大促降级开关、动态黑名单），请遵循以下步骤：

1. 在 `Nacos` 配置文件中新增配置项。
2. 在代码中注入 `CkDataBus` 监听变更（无需 `@RefreshScope`）。

```kotlin
@Component
class BusinessSwitchListener(dataBus: CkDataBus) {
    init {
        // 监听特定 DataId 的变更
        dataBus.register("ckai-demo-service.yaml") { dataId, content ->
            // 解析 content (String) 并更新内存变量
            log.info("配置已更新: $content")
        }
    }
}
```

## 5. 💾 数据库开发规范

1. **禁止物理删除**: 所有业务表必须包含 `is_deleted (tinyint)` 字段。
    - `Ckai-MyBatis` 模块已集成 `LogicDelete`，调用 `mapper.deleteById()` 即为软删除。
2. **自动填充**: 表结构建议包含标准审计字段，框架会自动填充值：
    - `create_time`, `update_time`
    - `create_by`, `update_by`
3. **分页查询**: 严禁全表扫描。必须使用 `MyBatis Plus` 提供的 `Page<T>` 对象进行分页。
4. **大事务**: `@Transactional` 方法内禁止进行 `RPC` 调用 `(Feign)` 或耗时操作，避免长事务导致数据库连接池耗尽。

## 6. 🛠️ 工具使用 (代码生成器)

为了提高效率，禁止手写 `CRUD` 代码。

1. 在 IDEA 中找到模块 `ckai-codegen`。
2. 打开 `src/main/kotlin/.../CodeGenerator.kt`。
3. 右键点击 main 函数 -> Run。
4. 在控制台按提示输入：
    - 数据库地址/账号/密码
    - 父包名 (如 `cn.icofun.biz.order`)
    - 表名 (如 `t_order,t_order_detail`)
5. 生成的代码将位于 `target/generated-code`，请手动复制到你的业务模块中。

## 7.📝 日志规范

- **工具**: 统一使用 `@Slf4j` (Java) 或 `LoggerFactory` (Kotlin)。
- **级别**:
    - **`ERROR`**: 影响业务正常流程，需要运维介入的错误。
    - **`WARN`**: 预期内的错误（如参数校验失败、库存不足），或者由于网络抖动导致的重试。
    - **`INFO`**: 关键业务节点（如“订单创建成功”、“支付回调收到”）。
    - **`DEBUG`**: 开发调试信息（生产环境通常关闭）。
- **格式**：禁止使用 `e.printStackTrace()`，必须使用 `log.error("msg", e)`。

> 遇到问题？ 请联系 [@ChongCi](https://github.com/ChongCi05)

package cn.icofun.common.rule.model

/**
 * 风控决策结果
 */
enum class RuleDecision(val code: String, val desc: String) {
    PASS("PASS", "放行"),
    REJECT("REJECT", "直接拒绝"),
    CHALLENGE("CHALLENGE", "验证挑战 (如弹出验证码)"),
    DEGRADE("DEGRADE", "降级服务 (只读模式/空数据)");
}
package cn.icofun.starter.security.config

import cn.icofun.starter.security.filter.JwtTokenFilter
import cn.icofun.starter.security.utils.JwtUtils
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.Ordered
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter

@AutoConfiguration
@EnableWebSecurity
@EnableMethodSecurity
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(JwtProperties::class)
@Import(JwtUtils::class)
class CkSecurityAutoConfiguration(
    private val jwtUtils: JwtUtils
) {
    @Bean
    fun securityFilterChain(http: HttpSecurity, jwtTokenFilter: JwtTokenFilter): SecurityFilterChain {
        return http
            .csrf { it.disable() }
            .formLogin { it.disable() }
            .httpBasic { it.disable() }
            // 既然是无状态 API，禁用 Session
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .authorizeHttpRequests { auth ->
                auth.requestMatchers(
                    "/actuator/**",
                    "/auth/login",
                    "/v3/api-docs/**",
                    "/swagger-ui/**"
                ).permitAll()
                    .anyRequest().authenticated()
            }
            // 🌟 将我们的身份填充拦截器挂载到安全链中
            .addFilterBefore(jwtTokenFilter, UsernamePasswordAuthenticationFilter::class.java)
            .build()
    }

    @Bean
    fun jwtTokenFilter(): JwtTokenFilter = JwtTokenFilter(jwtUtils)

    @Bean
    fun jwtTokenFilterRegistration(filter: JwtTokenFilter): FilterRegistrationBean<JwtTokenFilter> {
        return FilterRegistrationBean(filter).apply {
            order = Ordered.HIGHEST_PRECEDENCE + 10
            addUrlPatterns("/*")
        }
    }
}
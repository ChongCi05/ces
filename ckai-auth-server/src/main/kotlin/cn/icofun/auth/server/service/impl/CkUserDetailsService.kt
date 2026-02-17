package cn.icofun.auth.server.service.impl

import cn.icofun.auth.server.domain.entity.GlobalAccount
import cn.icofun.auth.server.service.IGlobalAccountService
import org.springframework.security.core.userdetails.User
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.stereotype.Service

@Service
class CkUserDetailsService(
    private val globalAccountService: IGlobalAccountService
): UserDetailsService {
    override fun loadUserByUsername(username: String): UserDetails {
        val account = globalAccountService.lambdaQuery()
            .eq(GlobalAccount::username, username)
            .or()
            .eq(GlobalAccount::mobile,username)
            .or()
            .eq(GlobalAccount::email, username)
            .one()
            ?: throw UsernameNotFoundException("User not found: %s".format(username))

        if (account.status != 1){
            throw UsernameNotFoundException("账号已被冻结或注销")
        }

        return User.builder()
            .username(account.id.toString())
            .password(account.passwordHash)
            .roles("USER")
            .disabled(false)
            .build()
    }
}
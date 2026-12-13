package com.mewrix.noxfalcon.engine.web

import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.UrlBasedCorsConfigurationSource
import org.springframework.web.filter.CorsFilter
import org.springframework.web.servlet.config.annotation.CorsRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/**
 * 全局 CORS 跨域配置，以最高优先级过滤器确保预检请求与 401/异常响应均携带跨域头。
 */
@Configuration
class WebCorsConfiguration : WebMvcConfigurer {
    private val allowedOrigins: List<String> = listOf("*")

    /**
     * 在 Spring MVC 层同步注册全局 CORS 规则，兼容预检处理器与拦截器链。
     *
     * @param registry CORS 映射注册表
     */
    override fun addCorsMappings(registry: CorsRegistry) {
        registry
            .addMapping("/api/**")
            .allowedOrigins(*allowedOrigins.toTypedArray())
            .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
            .allowedHeaders("*")
            .maxAge(PREFLIGHT_MAX_AGE_SECONDS)
    }

    /**
     * 注册全局 [CorsFilter]，优先于所有业务与鉴权过滤器执行。
     *
     * @return 最高优先级的 CORS 过滤器注册 Bean
     */
    @Bean
    fun corsFilter(): FilterRegistrationBean<CorsFilter> {
        val config =
            CorsConfiguration().apply {
                this.allowedOrigins = this@WebCorsConfiguration.allowedOrigins
                allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                allowedHeaders = listOf("*")
                maxAge = PREFLIGHT_MAX_AGE_SECONDS
            }

        val source =
            UrlBasedCorsConfigurationSource().apply {
                registerCorsConfiguration("/**", config)
            }

        return FilterRegistrationBean(CorsFilter(source)).apply {
            order = Ordered.HIGHEST_PRECEDENCE
        }
    }

    companion object {
        private const val PREFLIGHT_MAX_AGE_SECONDS = 3600L
    }
}

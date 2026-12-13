package com.mewrix.noxfalcon.engine.web

import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.security.SecurityScheme
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * OpenAPI 全局元信息与 Bearer 认证方案配置，供前端 `console` 生成与联调接口契约。
 */
@Configuration
class OpenApiConfiguration {
    /**
     * 构建包含引擎元信息与 Bearer Token 安全方案的 OpenAPI 定义。
     *
     * @return OpenAPI 文档模型
     */
    @Bean
    fun engineOpenApi(): OpenAPI =
        OpenAPI()
            .info(
                Info()
                    .title("NoxFalcon Engine API")
                    .version("v1")
                    .description("NoxFalcon 控制平面服务端接口文档"),
            ).components(
                Components().addSecuritySchemes(
                    BEARER_AUTH_SCHEME,
                    SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("Opaque Token")
                        .description("通过 /api/v1/auth/login 获取的不透明会话令牌"),
                ),
            )

    companion object {
        const val BEARER_AUTH_SCHEME = "bearerAuth"
    }
}

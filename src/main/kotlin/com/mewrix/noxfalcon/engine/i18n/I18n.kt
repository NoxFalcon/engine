package com.mewrix.noxfalcon.engine.i18n

import com.mewrix.noxfalcon.engine.web.ApiErrorCode
import org.springframework.context.MessageSource
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.servlet.LocaleResolver
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver
import java.util.Locale

/**
 * 国际化区域解析配置，缺省请求头时固定回落为英文，避免受宿主机系统语言影响。
 */
@Configuration
class I18nConfiguration {
    /**
     * 注册基于 `Accept-Language` 请求头的区域解析器。
     *
     * @return 区域解析器
     */
    @Bean
    fun localeResolver(): LocaleResolver =
        AcceptHeaderLocaleResolver().apply {
            setDefaultLocale(Locale.ENGLISH)
        }
}

/**
 * 国际化消息解析组件，按当前请求的语言环境解析标准化文案。
 */
@Component
class I18n(
    private val messageSource: MessageSource,
) {
    /**
     * 根据消息标签与当前请求语言解析文案，未命中时回退返回标签本身。
     *
     * @param tag 消息标签键
     * @param args 占位符参数
     * @return 本地化后的消息文本
     */
    fun getMessage(
        tag: String,
        vararg args: Any,
    ): String = messageSource.getMessage(tag, args, tag, LocaleContextHolder.getLocale()) ?: tag

    /**
     * 根据状态码契约定义的标签解析本地化消息。
     *
     * @param errorCode 状态码实例
     * @param args 占位符参数
     * @return 本地化后的消息文本
     */
    fun getMessage(
        errorCode: ApiErrorCode,
        vararg args: Any,
    ): String = getMessage(errorCode.tag, *args)

    /**
     * 按指定区域与状态码契约标签解析本地化消息。
     *
     * @param errorCode 状态码实例
     * @param locale 目标区域
     * @param args 占位符参数
     * @return 本地化后的消息文本
     */
    fun getMessage(
        errorCode: ApiErrorCode,
        locale: Locale,
        vararg args: Any,
    ): String = messageSource.getMessage(errorCode.tag, args, errorCode.tag, locale) ?: errorCode.tag
}

package com.mewrix.noxfalcon.engine.pipeline

import groovy.lang.Binding
import org.springframework.beans.factory.DisposableBean
import org.springframework.stereotype.Component
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 基于 Java 虚拟线程的 Groovy 脚本运行时，配合 [GroovyCompiler] 在隔离虚拟线程中编译并执行脚本。
 */
@Component
class GroovyRuntime(
    private val compiler: GroovyCompiler,
) : DisposableBean {
    private val executor: ExecutorService =
        Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("noxfalcon-groovy-", 0).factory(),
        )

    /**
     * 提交 Groovy 脚本至独立的 Java 虚拟线程异步编译并执行。
     *
     * @param scriptText Groovy 脚本文本
     * @param binding 注入脚本上下文的变量与闭包绑定
     * @return 承载脚本返回值或编译/执行异常的 [CompletableFuture]
     */
    fun submit(
        scriptText: String,
        binding: Binding = Binding(),
    ): CompletableFuture<Any?> =
        CompletableFuture.supplyAsync(
            {
                val script = compiler.compile(scriptText)
                script.binding = binding
                script.run()
            },
            executor,
        )

    /**
     * 应用关闭时释放虚拟线程执行器资源。
     */
    override fun destroy() {
        executor.shutdownNow()
    }
}

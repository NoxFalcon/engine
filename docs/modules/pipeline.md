# 流水线编排与调度模块（`pipeline/`）

`pipeline/` 模块负责 Groovy 声明式流水线脚本的沙箱编译校验、节点工作目录预分配、非阻塞队列调度、实时增量日志缓存、Cron 定时触发以及运行记录持久化。

## 1. 核心架构与执行时序

```mermaid
sequenceDiagram
    participant Console
    participant Ctrl as PipelineController
    participant Sched as PipelineScheduler
    participant RunDB as PipelineRunMapper
    participant WS as DeviceWorkspaceManager
    participant Disp as DeviceTaskDispatcher
    participant Talon

    Console->>Ctrl: POST /api/v1/pipelines/{id}/runs
    Ctrl->>Sched: enqueue(pipelineId, script)
    Sched->>RunDB: insertRun(QUEUED)
    Ctrl-->>Console: 201 Created (runId, QUEUED)
    Note over Sched: 虚拟线程轮询维护队列，离线节点排队等待并支持非阻塞跳过
    Sched->>RunDB: markRunStarted(RUNNING)
    Sched->>WS: prepareWorkspace(publicKey, pipelineId)
    WS->>Talon: PrepareWorkspaceRequest
    Talon-->>WS: PrepareWorkspaceResult(workspacePath)
    Sched->>RunDB: insertTaskRun(RUNNING)
    Sched->>Disp: dispatchShellAndWait(onDispatched)
    Disp->>Talon: ExecuteShellRequest(workingDir, timeoutSeconds)
    loop 执行期间增量流
        Talon-->>Sched: DeviceTaskOutputChunkEvent(stdout/stderr)
        Console->>Ctrl: GET /api/v1/pipelines/{id}/runs
        Ctrl-->>Console: 叠加内存实时输出流返回
    end
    Talon-->>Disp: ExecuteShellResult(exitCode, stdout, stderr)
    Sched->>RunDB: completeTaskRun + completeRun(SUCCEEDED/FAILED/CANCELLED)
```

## 2. 技术实现细节

- **Groovy 沙箱编译器（`GroovyCompiler`）**：
  - 启用 `SecureASTCustomizer` 严格白名单，仅允许安全语句与表达式（含 `NamedArgumentListExpression` 以支持 `env KEY: 'val'` 命名参数写法）；
  - 禁用 `System`、`Runtime`、`Class`、`Thread`、`File` 等敏感接收者类型，防止脚本越权访问宿主进程。
- **双模式 DSL 设计（`PipelineDsl` + `dsl/*`）**：
  - `PipelineDslSymbol` 作为唯一事实来源，同时驱动 Groovy 闭包委派与 `GET /api/v1/pipelines/completions` 前端编辑器自动补全；
  - `PipelineBlockDsl`、`AgentDsl`、`TriggersDsl`、`TasksDsl` 在同一 DSL 文件内提供保存期静态校验（`check`）与运行期执行（`runtime`）双入口：保存时仅解析与校验结构并提取 `name`、`description`、`triggers`、`env`、`tasks`，不触发设备下发；
  - 运行期由 `PipelineSandboxRuntime` 在受限虚拟线程中执行脚本并通过 `stepExecutor` 回调逐个派发步骤，支持立即中断销毁超时脚本。
- **非阻塞队列调度器（`PipelineScheduler`）**：
  - 通过 `SmartLifecycle` 启动后台虚拟线程调度循环，并发上限由 `Semaphore(maxConcurrentRuns)` 控制（默认 `4`）；
  - 目标 `agent { name '...' }` 不在线时保留为 `QUEUED`（`Waiting for agent '...' to come online`）等待节点上线，队列后续就绪任务可非阻塞跳过离线队头；超过 `DEFAULT_QUEUE_TIMEOUT`（5 分钟）自动取消为 `CANCELLED`；
  - 应用启动就绪时通过 `@EventListener(ApplicationReadyEvent::class)` 执行 `recoverIncompleteRuns()`，将停机遗留的 `QUEUED` / `RUNNING` 运行收敛为 `FAILED`。
- **工作目录预分配、环境变量与单步超时**：
  - 调度派发前调用 `DeviceWorkspaceManager.prepareWorkspace` 向目标节点发送 `PrepareWorkspaceRequest`，返回并记录节点侧 `workspacePath`；
  - `env` 支持 `pipeline` 级与 `task` 级声明（任务级覆盖流水线级），变量名强制校验为 `[A-Za-z_][A-Za-z0-9_]*`；调度器依据 `workspacePath` 判定目标节点系统（Windows 使用 `$env:KEY = '...'`，Unix 使用 `export KEY='...'`）并做单引号安全转义注入，同时数据库 `pipeline_task_runs.script` 保留用户原始脚本展示；
  - `timeout(seconds)` 作用于当前 `task` 内的 `sh` 步骤，直接透传至 `ExecuteShellRequest.timeout_seconds`。
- **实时日志流缓存与运行取消**：
  - `DeviceTaskDispatcher.dispatchShell` 在向 WebSocket 发送任务帧**之前**即触发 `onTaskCreated` 回调，确保 `PipelineScheduler` 在任何回包到达前完成 `taskId -> ActiveRunContext` 注册，消除超快响应的时序竞态；
  - 运行中收到 `DeviceTaskOutputChunkEvent` 时追加至内存缓冲区（单步上限 512 KiB），查询 `listTaskRuns(runId)` 时自动叠加到 `RUNNING` 步骤的 `stdout` / `stderr` 字段；
  - 调用 `cancelRun(runId)` 时：排队中任务直接移出队列标记 `CANCELLED`；运行中任务设置取消标志并调用 `DeviceTaskDispatcher.cancelTask(taskId)` 下发 `CancelTaskRequest` 中止设备子进程，同时立即唤醒等待线程。
- **Cron 定时触发器（`PipelineCronScheduler`）**：
  - `TriggersDsl.parseCronExpression` 兼容 5 段标准 Unix Cron（自动补前导秒 `0`）与 6 段 Spring Cron；
  - 每 10 秒巡检已配置 `triggers { cron('...') }` 的流水线，首次发现仅记录基准时间避免补发历史任务，到期后自动调用 `pipelineScheduler.enqueue`。

## 3. DSL 语法示例

```groovy
pipeline {
  name 'build-and-verify'
  description '在目标节点执行构建与校验'
  env APP_ENV: 'prod', SHARED: 'base'

  agent {
    name 'win'
  }

  triggers {
    manual()
    cron('0 */5 * * * *')
  }

  tasks {
    task('build') {
      env SHARED: 'override'
      timeout(60)
      sh 'Write-Output "APP=$env:APP_ENV SHARED=$env:SHARED"'
    }
  }
}
```

## 4. 接口清单

| 接口 | 鉴权 | 说明 |
| --- | --- | --- |
| `GET /api/v1/pipelines/completions` | 管理员 Bearer | 查询 DSL 关键字、作用域、签名与代码片段补全元信息 |
| `GET /api/v1/pipelines` | 管理员 Bearer | 按最近更新时间倒序返回流水线列表 |
| `POST /api/v1/pipelines` | 管理员 Bearer | 校验 Groovy 沙箱与 DSL 结构后创建流水线（`201 Created`） |
| `GET /api/v1/pipelines/{id}` | 管理员 Bearer | 查询单条流水线详情 |
| `PUT /api/v1/pipelines/{id}` | 管理员 Bearer | 校验脚本并更新流水线定义 |
| `DELETE /api/v1/pipelines/{id}` | 管理员 Bearer | 删除流水线 |
| `POST /api/v1/pipelines/{id}/runs` | 管理员 Bearer | 手动触发运行（需声明 `triggers { manual() }`，`201 Created`） |
| `GET /api/v1/pipelines/runs` | 管理员 Bearer | 跨流水线按入队时间倒序查询全局最近运行记录（支持 `?limit=`，`1~100`） |
| `GET /api/v1/pipelines/{id}/runs` | 管理员 Bearer | 查询指定流水线的历史运行列表（含 `tasks` 步骤日志） |
| `GET /api/v1/pipelines/runs/{runId}` | 管理员 Bearer | 查询单次构建详情及任务步骤执行日志 |
| `POST /api/v1/pipelines/runs/{runId}/cancel` | 管理员 Bearer | 取消排队中或运行中的构建并中止设备侧任务 |

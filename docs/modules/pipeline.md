# 流水线编排与调度模块（`pipeline/`）

`pipeline/` 模块负责 Groovy 声明式流水线脚本的沙箱编译校验、节点工作目录预分配、任务队列调度、实时输出流缓存与运行持久化。

## 核心组件

- **Groovy 沙箱与 DSL**：
  - `GroovyCompiler`：基于 `SecureASTCustomizer` 的严格白名单沙箱（禁止系统调用，限制循环与不安全表达式）。
  - `PipelineBlockDsl`、`AgentDsl`、`TriggersDsl`、`TasksDsl`：同一 DSL 文件内提供保存期静态校验（`check`）与运行期执行（`runtime`）双入口。
  - `PipelineDslSymbol`：后端唯一事实来源，同时驱动 `/api/v1/pipelines/completions` 编辑器补全与文档提示。
- **调度与定时触发**：
  - `PipelineScheduler`：参考 Jenkins Queue 模型，支持按 `agent { name '...' }` 匹配在线设备、离线节点自动入队等待与超时取消、非阻塞队头跳过、执行前 `PrepareWorkspaceRequest` 工作目录预分配、实时 `DeviceTaskOutputChunkEvent` 增量输出缓存，以及 `QUEUED` / `RUNNING` 任务取消（向 `talon` 下发 `CancelTaskRequest`）。
  - `PipelineCronScheduler`：每 10 秒巡检已声明 `triggers { cron('...') }`（支持 5 段标准 Unix 与 6 段 Spring 格式）的流水线并自动入队。
- **运行持久化**：
  - `V1797427012__init_pipelines.sql`、`V1797500000__init_pipeline_runs.sql`：分别持久化 `pipelines`、`pipeline_runs` 与 `pipeline_task_runs`（`exitCode`、`stdout`、`stderr`、`errorMessage`）。
  - `PipelineScheduler.recoverIncompleteRuns()`：服务启动就绪时自动将上次遗留的 `QUEUED` / `RUNNING` 记录收敛为 `FAILED`。

## 支持的 DSL 语法示例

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

## 主要 REST 接口

- `GET /api/v1/pipelines/completions`：查询 DSL 关键字补全元信息
- `GET / POST / PUT / DELETE /api/v1/pipelines`：流水线 CRUD（保存时同步校验 DSL 并提取 `name`、`description`、`triggers`）
- `POST /api/v1/pipelines/{id}/runs`：手动触发运行（需声明 `triggers { manual() }`）
- `GET /api/v1/pipelines/runs?limit=20`：跨流水线查询全局最近运行记录
- `GET /api/v1/pipelines/{id}/runs` 与 `GET /api/v1/pipelines/runs/{runId}`：查询流水线历史运行或单次构建详情（含 `tasks` 步骤日志）
- `POST /api/v1/pipelines/runs/{runId}/cancel`：取消排队中或执行中的运行任务

# 节点式工作流模块（`workflow`）

## 1. 画布模型与节点类型

- **画布定义（`workflows`）**：工作流由节点列表（`nodes`）与有向连线列表（`edges`）构成。保存与运行时共同校验工作流名称、节点 ID 非空且不重复、连线端点有效且无自环，并强制：
  1. 至少包含 **1 个** 触发器节点（可多个并存）；
  2. 触发器节点不得拥有上游入边；
  3. 所有非触发器节点必须存在上游入边且从至少一个触发器可达（多源 BFS 校验），不允许无触发器前置的节点。
- **节点分类与支持类型（`WorkflowNodeKind` / `WorkflowNodeTypes`）**：
  - `TRIGGER` 类（独立触发器节点类别，当前仅支持以下两种）：
    - `trigger.manual`（`ManualTriggerHandler`）：手动触发起点节点。
    - `trigger.schedule`（`ScheduleTriggerHandler`）：定时触发起点节点，需在 `config` 中配置合法的 Spring 6 位 Cron 表达式 `cron` 及可选 `timezone`（`ZoneId`）。
  - `ACTION` 类：
    - `device.shell`：设备 Shell 执行节点，通过 `config` 指定 `deviceId`、`script`（支持 `{{ $input.<field> }}` 与 `{{ $nodes.<nodeId>.<field> }}` 上下文变量插值）与可选 `timeoutSeconds`，由 `WorkflowRunner` 调用内部 `DeviceTaskDispatcher.dispatchShell` 向目标在线设备下发任务。
    - `logic.if`：条件分支节点，拥有 `"true"` 与 `"false"` 两个输出端口；通过 `config` 配置 `left`（支持模板表达式）、`operator`（`equals`、`not_equals`、`contains`、`not_contains`、`regex`、`gt`、`lt`）与 `right`，命中对应分支继续执行，未命中分支及专属下游节点自动标记为 `SKIPPED`。
- **节点禁用（`disabled`）**：任意节点可标记 `disabled = true`。定时触发器禁用后不会注册 Cron 调度；执行阶段遇到禁用节点直接记为 `SKIPPED`。

## 2. 事件驱动 DAG 执行流程

```mermaid
sequenceDiagram
    participant Console as Console (管理员)
    participant Ctrl as WorkflowController
    participant Runner as WorkflowRunner
    participant RunDB as WorkflowRunMapper
    participant Dispatcher as DeviceTaskDispatcher
    participant WS as TalonWebSocketHandler

    Console->>Ctrl: POST /api/v1/workflows/{id}/runs
    Ctrl->>Runner: startRun(workflow)
    Runner->>Runner: Kahn 拓扑判环 (有环返回 400)
    Runner->>RunDB: 创建 workflow_runs + workflow_node_runs
    Runner->>Runner: 推进就绪节点 (trigger.manual -> SUCCEEDED)
    Runner->>Dispatcher: dispatchShell(deviceId, script, timeout)
    Runner->>RunDB: 标记 device.shell 节点为 RUNNING (绑定 taskId)
    Ctrl-->>Console: 201 Created { runId, status, nodes }

    WS->>WS: 收到 Talon ExecuteShellResult 并更新 device_tasks
    WS-->>Runner: 发布 DeviceTaskCompletedEvent
    Runner->>RunDB: 回写节点终态与 outputJson
    Runner->>Runner: 推进下游就绪节点或收敛 workflow_runs 终态
```

## 3. 核心机制

- **触发器调度引擎（`WorkflowTriggerEngine`）**：通过 `WorkflowTriggerHandler` SPI 统一管理触发器校验、应用就绪全量加载（`ApplicationReadyEvent`）、工作流增删改与 `active` 开关热同步、以及停机释放；当工作流 `active = false` 时注销全部定时触发器（不影响手动测试触发）。`ScheduleTriggerHandler` 使用独立的 4 线程 `ThreadPoolTaskScheduler`（`workflow-trigger-`）调度 Cron 任务，与系统定时清理池隔离。
- **SSE 实时事件流（`WorkflowRunEventBroadcaster`）**：通过 `GET /api/v1/workflows/{id}/events` 推送 `connected`、`run.started`、`node.updated`、`node.output`（来自 `talon` 的增量标准输出/错误流）与 `run.completed` 事件，支撑前端无轮询实时状态与流式日志展示。
- **上下文变量插值与运行取消**：`WorkflowRunner` 在下发 `device.shell` 与求值 `logic.if` 前解析 `{{ $input.<field> }}` 与 `{{ $nodes.<nodeId>.<field> }}`（对 `stdout`/`stderr` 自动裁剪末尾换行）；调用 `POST /api/v1/workflows/{id}/runs/{runId}/cancel` 时，向活跃设备任务下发 `CancelTaskRequest` 并将运行与活跃节点收敛为 `CANCELLED`。
- **多触发器分支隔离与手动触发约束**：当定时触发器拉起工作流时，会携带 `triggerNodeId` 调用 `WorkflowRunner.startRun`，仅激活本次触发的触发器节点；其余未触发的触发器节点及仅依赖它们的下游分支自动记为 `SKIPPED`，多触发器汇合节点在至少一个上游 `SUCCEEDED` 时继续执行。当手动调用 `POST /api/v1/workflows/{id}/runs` 未传入 `triggerNodeId` 时，仅激活已启用的 `trigger.manual` 节点；若无可用手动触发器则返回 `400 INVALID_WORKFLOW_REQUEST`（不会回退触发定时节点）。
- **单次运行命名与可观测摘要**：每次运行自动生成工作流内递增 `runNumber`（`1, 2, ...`）与 `runName`（未传自定义名称时默认 `#<runNumber>`）；运行记录查询提取触发本次运行的 `triggerType`（`trigger.manual` / `trigger.schedule`），节点运行明细按实际执行顺序排序并从工作流定义反查补充 `nodeLabel`；工作流列表摘要附带最近 `20` 次运行 `recentRuns` 供前端构建条形图浏览。
- **Kahn 算法成环校验**：启动运行前对有向图执行入度统计与队列遍历，若已访问节点数小于总节点数则拒绝执行并返回 `400 WORKFLOW_CYCLE_DETECTED`。
- **按 `runId` 并发保护**：`WorkflowRunner` 为每个活跃 `runId` 维护独立 `ReentrantLock`，确保初始推进与 `DeviceTaskCompletedEvent` 异步回调对同一运行实例的状态机转换串行有序，并在运行收敛到终态后释放锁对象。
- **去耦合事件通知**：`TalonWebSocketHandler` 与 `WorkflowRunner` 之间通过 Spring `ApplicationEventPublisher` / `@EventListener` 传递 `DeviceTaskCompletedEvent`，避免 `device` 与 `workflow` 模块产生循环依赖。
- **下游失败传播与收敛**：当任意前置节点处于 `FAILED` 时，仅依赖失败分支或无法再继续的运行实例会在所有活跃节点结束后收敛为 `FAILED`；若存在其他 `SKIPPED` / 成功路径，仅当前置节点均为 `SUCCEEDED` 或 `SKIPPED` 且至少满足可执行条件时继续推进。

## 4. 接口清单

| 接口 | 鉴权 | 说明 |
| --- | --- | --- |
| `GET /api/v1/workflows/node-types` | 管理员 Bearer | 查询内置节点类型目录、分类（`TRIGGER`/`ACTION`）、端口及配置 Schema（支持国际化） |
| `GET /api/v1/workflows` | 管理员 Bearer | 按最近更新时间倒序返回工作流摘要列表（含 `active`、`nodeCount`、`triggerTypes`、`lastRunStatus`、`lastRunAt`、`recentRuns`） |
| `GET /api/v1/workflows/runs` | 管理员 Bearer | 跨工作流查询全局运行历史（支持 `?status=`、`?workflowId=`、`?limit=`，附带 `workflowName`、`triggerType`、`runNumber`、`runName`） |
| `POST /api/v1/workflows` | 管理员 Bearer | 校验节点与连线合法性后创建工作流（`201 Created`） |
| `GET /api/v1/workflows/{id}` | 管理员 Bearer | 查询工作流完整节点、状态与连线定义 |
| `PUT /api/v1/workflows/{id}` | 管理员 Bearer | 全量更新工作流定义并热同步触发器 |
| `PATCH /api/v1/workflows/{id}/active` | 管理员 Bearer | 快捷切换工作流全局 `active` 启用/停用状态并同步定时触发器 |
| `DELETE /api/v1/workflows/{id}` | 管理员 Bearer | 删除工作流（级联清理运行记录并注销触发器） |
| `POST /api/v1/workflows/{id}/runs` | 管理员 Bearer | 触发一次工作流运行（可选请求体 `{ triggerNodeId, runName }`）并返回初始节点快照（`201 Created`） |
| `GET /api/v1/workflows/{id}/runs` | 管理员 Bearer | 按开始时间倒序返回运行列表（支持 `?status=` 与 `?limit=` 筛选，含 `triggerType`、`runNumber`、`runName`） |
| `GET /api/v1/workflows/{id}/runs/{runId}` | 管理员 Bearer | 查询单次运行的总体状态、触发类型、运行名称及按执行顺序排列的节点明细（含 `nodeLabel`） |
| `POST /api/v1/workflows/{id}/runs/{runId}/cancel` | 管理员 Bearer | 取消正在运行的工作流并向设备下发 `CancelTaskRequest` 中止任务 |
| `GET /api/v1/workflows/{id}/events` | 管理员 Bearer | 订阅工作流 SSE 实时执行事件流（支持可选 `?runId=` 过滤） |

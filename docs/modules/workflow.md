# 节点式工作流模块（`workflow`）

## 1. 画布模型与节点类型

- **画布定义（`workflows`）**：工作流由节点列表（`nodes`）与有向连线列表（`edges`）构成，保存时校验工作流名称、节点 ID 非空且不重复、节点类型合法、连线端点均存在于当前节点集合且不出现自环。
- **支持节点类型（`WorkflowNodeType`）**：
  - `trigger.manual`：手动触发起点节点，无前置条件即可直接完成为 `SUCCEEDED`。
  - `device.shell`：设备 Shell 执行节点，通过 `parameters` 指定 `deviceId`、`script` 与可选 `timeoutSeconds`，由 `WorkflowRunner` 调用内部 `DeviceTaskDispatcher.dispatchShell` 向目标在线设备下发任务。
- **节点禁用（`disabled`）**：任意节点可标记 `disabled = true`，执行器遇到禁用节点时直接将其记为 `SKIPPED` 并继续放行下游拓扑节点。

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

- **Kahn 算法成环校验**：启动运行前对有向图执行入度统计与队列遍历，若已访问节点数小于总节点数则拒绝执行并返回 `400 WORKFLOW_CYCLE_DETECTED`。
- **按 `runId` 并发保护**：`WorkflowRunner` 为每个活跃 `runId` 维护独立 `ReentrantLock`，确保初始推进与 `DeviceTaskCompletedEvent` 异步回调对同一运行实例的状态机转换串行有序，并在运行收敛到终态后释放锁对象。
- **去耦合事件通知**：`TalonWebSocketHandler` 与 `WorkflowRunner` 之间通过 Spring `ApplicationEventPublisher` / `@EventListener` 传递 `DeviceTaskCompletedEvent`，避免 `device` 与 `workflow` 模块产生循环依赖。
- **下游失败传播与收敛**：当任意前置节点处于 `FAILED` 时，仅依赖失败分支或无法再继续的运行实例会在所有活跃节点结束后收敛为 `FAILED`；若存在其他 `SKIPPED` / 成功路径，仅当前置节点均为 `SUCCEEDED` 或 `SKIPPED` 且至少满足可执行条件时继续推进。

## 4. 接口清单

| 接口 | 鉴权 | 说明 |
| --- | --- | --- |
| `GET /api/v1/workflows` | 管理员 Bearer | 按最近更新时间倒序返回工作流摘要列表 |
| `POST /api/v1/workflows` | 管理员 Bearer | 校验节点与连线合法性后创建工作流（`201 Created`） |
| `GET /api/v1/workflows/{id}` | 管理员 Bearer | 查询工作流完整节点与连线定义 |
| `PUT /api/v1/workflows/{id}` | 管理员 Bearer | 全量更新工作流定义 |
| `DELETE /api/v1/workflows/{id}` | 管理员 Bearer | 删除工作流（级联清理运行记录） |
| `POST /api/v1/workflows/{id}/runs` | 管理员 Bearer | 触发一次工作流运行并返回初始节点执行快照（`201 Created`） |
| `GET /api/v1/workflows/{id}/runs` | 管理员 Bearer | 按开始时间倒序返回指定工作流的历史运行列表 |
| `GET /api/v1/workflows/{id}/runs/{runId}` | 管理员 Bearer | 查询单次运行的总体状态与各节点执行明细 |

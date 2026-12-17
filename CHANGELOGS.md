# Changelog

All notable changes to **NoxFalcon Engine** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

## [v2026.12.17-2241] - 2026-12-17

### Fixed

- 移除 `PipelineSandboxRuntime` 与 `PipelineScheduler` 的默认 30 秒沙盒总超时限制，避免长耗时步骤被误杀。
- 为 `TalonWebSocketHandler` 增加 90 秒无心跳僵尸会话定时清理（`evictStaleSessions`），避免半开连接长期显示在线。

### Changed

- 将 `build.gradle.kts` 版本号同步为 `2026.12.17-2241`。

## [v2026.12.17] - 2026-12-17

### Added

- **流水线 CRUD 与 Groovy DSL**：
  - 新增 `pipelines` 表迁移、`PipelineMapper` 与 `PipelineController` 基础接口，支持 DSL 补全元信息查询（`GET /api/v1/pipelines/completions`）。
  - 基于 `GroovyCompiler` 严格白名单沙箱与双模式 Delegate（`check` / `runtime`），支持 `pipeline`、`name`、`description`、`env`、`agent { name '...' }`、`triggers { manual(); cron('...') }`、`tasks { task('...') { env; timeout; sh } }` 及国际化校验错误提示。
- **调度器与运行持久化**：
  - 新增 `PipelineSandboxRuntime` 与非阻塞队列调度器 `PipelineScheduler`，支持离线节点排队等待、节点上线自动调度、排队超时取消、以及服务启动时遗留运行记录收敛（`recoverIncompleteRuns`）。
  - 新增 `pipeline_runs` 与 `pipeline_task_runs` 表迁移及 `PipelineRunMapper`，持久化运行快照与步骤级 `stdout` / `stderr` / `exitCode`。
  - 新增 `PipelineCronScheduler`，支持 5 段标准 Unix 与 6 段 Spring Cron 表达式自动定时触发。
  - 新增运行取消接口（`POST /api/v1/pipelines/runs/{runId}/cancel`）与跨流水线全局最近运行查询接口（`GET /api/v1/pipelines/runs`）。
  - 支持运行中步骤通过 `DeviceTaskOutputChunkEvent` 实时缓存并回传增量日志流。
- **设备管理与工作目录**：
  - 新增 `DeviceWorkspaceManager`，在任务执行前向 `talon` 下发 `PrepareWorkspaceRequest` 预分配工作目录。

### Changed

- 同步 `proto` 子模块至 `NoxFalcon/protocol` `release` 分支及 tag `v2026.12.17`（包含工作目录预分配与 `ExecuteShellRequest.working_dir` 定义）。
- 将 `build.gradle.kts` 版本号同步为 `2026.12.17`。

### CI & Build

- 新增 GitHub Actions 工作流（[ci.yml](.github/workflows/ci.yml)），覆盖 Spotless 检查、单元测试、`bootJar` 打包、Docker 镜像构建与独立镜像包（`engine-docker-image.tar.gz`）导出以及 Release 自动发布。
- 新增 [Dockerfile](Dockerfile)、[.dockerignore](.dockerignore) 与独立拉取/导入式 [docker-compose.yml](docker-compose.yml)。

### Documentation

- 更新 [README.md](README.md) 并新增流水线模块文档 [docs/modules/pipeline.md](docs/modules/pipeline.md)。

[v2026.12.17-2241]: https://github.com/NoxFalcon/engine/compare/v2026.12.17...v2026.12.17-2241
[v2026.12.17]: https://github.com/NoxFalcon/engine/commits/v2026.12.17

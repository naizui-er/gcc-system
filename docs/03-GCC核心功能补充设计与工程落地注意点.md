# 03. GCC 核心功能补充设计与工程落地注意点

> **编写目的**：当前原型为了快速演示闭环，在执行引擎、任务互斥、工作流编排、多源 CMDB、监控基线及安全性上存在若干简化或模拟实现。本文档系统梳理从原型走向**万台级生产系统**时必须补齐的设计细节与工程避坑红线。

---

## 一、核心工程缺口与补充设计清单

### 1.1 异步长任务执行引擎与 CI 分布式互斥锁（解决 `ERR_BUSY` 占位问题）
* **原型现状**：`server/engine/executor.ts` 在 HTTP 请求线程内同步执行并返回结果；`server/routes/control.ts` 第 675 行传入 `busyCiIds: new Set()`，实际未做并发锁定；长耗时操作（如主备切换、大文件清理、批量脚本）直接阻塞请求。
* **生产设计**：
  1. **全异步作业状态机**：
     `accepted` → `waiting_approval`（若触发四眼审批）→ `queued` → `running` → `verifying` → `closed` / `partial_success` / `manual_required` / `failed` / `cancelled`。
  2. **CI 级分布式互斥锁（Redisson）**：
     - 下发前对 `targetCiIds` 按字典序加锁 `gcc:lock:ci:{ciId}`（避免多目标死锁），锁内写入当前 `jobId`；
     - 若任意目标 CI 已被其他变更类作业持有锁，立即拒绝并返回标准错误码 **`ERR_BUSY`**；只读巡检类动作（`riskLevel = low` 且声明 `readOnly = true`）可配置为共享读锁不阻塞。
  3. **实时步进日志流（SSE）**：
     - Python `ansible-runner` 每完成一个 Task 回调或推消息至 Redis Stream `gcc:job:events:{jobId}`，Java 控制面通过 `GET /api/control/jobs/{jobId}/stream`（SSE）实时推送至 Vue 3 前端步骤回放面板。
  4. **自愈后置静默等待与复查窗口**：
     - 动作执行完毕进入 `verifying` 态后，必须按动作声明的 `verifyDelaySec`（默认 15~30s，等待主机释放文件句柄及 Prometheus/Zabbix 完成下一轮抓取）延迟回读真实指标；
     - 严格守住**“单次自愈不自动重试”底线**：复查一次仍不达标，立即将关联 CI 状态置为 `manual_locked`、生成 `manual_tasks` 并通过 Outbox 上报 ECC。

### 1.2 可视化编排（Studio）真实 DAG 执行引擎
* **原型现状**：`server/routes/portal.ts` 执行工作流时只是遍历 `nodes` 数组顺序生成步骤，忽略了 `edges` 连线方向与 `condition` 分支表达式。
* **生产设计**：
  1. **真 DAG 拓扑调度器**：基于 Kahn 算法做拓扑分层，支持**串行**、**条件分支**（评估 `edge.conditionExpr`，例如 `${prev.exitCode == 0}` 或 `${metrics.disk_used_percent < 80}`）以及**并行扇出/扇入**。
  2. **上下文变量总线（Execution Context）**：每个节点将结构化 JSON 输出写入上下文 `ctx.nodes[nodeId].output`，下游节点参数支持安全模板引用（如 `{{nodes.diag_1.output.primaryNodeIp}}`）。
  3. **`approval` 审批节点真实挂起与唤醒**：当编排流转至 `approval` 节点时，流程状态挂起为 `waiting_approval`，创建 `sys_approval_requests`（四眼审批单）；审批通过后由事件监听器从断点继续调度后续节点，超时未批自动转 `cancelled` 并记录审计。
  4. **单节点超时与补偿回滚策略**：每个动作节点可绑定 `timeoutSec` 与 `onFail: abort | continue | run_rollback`。

### 1.3 多源 CMDB 冲突仲裁与 CI 失联老化机制
* **原型现状**：原型仅有单源种子和人工发现入库，未处理同一设备被多个通道同时发现的合并与冲突问题。
* **生产设计**：
  1. **补充网格与外部主键模型**：
     - `grids` 表补充 `grid_mode (newborn|legacy)`、`vendor_platform`、`capability_level (L1|L2|L3)`、`adapter_endpoint`；
     - `cis` 表补充 `external_source`、`external_id`、`fingerprint_sn` 并建立 `(external_source, external_id)` 唯一索引。
  2. **多源归一匹配规则（Reconciliation Identity）**：
     入库前按优先级查重：`① (external_source, external_id)` → `② 非空标准 S/N 序列号 (serialNumber)` → `③ 同一元网格内管理 IP (ip)`。命中既有 CI 时进入**属性比对合并**而非重复建卡。
  3. **属性级权威源优先级（Source of Truth）**：
     - `collectMode = 'manual'` 字段（责任人、机柜、U位、维保、信创标识等）：**GCC 人工录入永远最高优先级，任何外部采集不得覆盖**；
     - `collectMode = 'auto'` 字段：按源优先级 `带外 Redfish/IPMI > 厂商云管 Adapter (ManageOne/vCenter) > 带内 Agent` 刷新，并保留变更前后的审计记录。
  4. **失联老化（Aging）策略**：
     - 连续 3 次周期未采集到的 CI，标记为 `collect_status = 'unreachable'` 并产生运维提示，**绝不静默物理删除**，确保历史告警、工单与审计溯源不出现悬空引用。

### 1.4 监控动态基线计算与告警降噪引擎
* **原型现状**：`GET /api/monitor/metrics/:ciId` 的动态基线与 `fixedWindowThreshold` 为函数生成的平滑曲线；告警收敛缺少抖动与根因拓扑抑制。
* **生产设计**：
  1. **动态基线定时任务**：每日凌晨异步任务从 VictoriaMetrics 拉取过去 14 天同星期/同时段的指标分片，计算 `P95 + learningOffsetPct` 写入 `metric_baselines` 缓存表；若当前处于 `threshold_rules.windowRange` 业务高峰窗口，自动叠加 `windowThreshold` 避免误报。
  2. **三级告警收敛与降噪**：
     - **指纹合并（Deduplication）**：以 `hash(gridId + ciId + metricName + ruleId)` 为 `fingerprint`，活跃期内重复触发只累加 `occurCount` 与刷新 `lastAt`；
     - **维护态静默（Maintenance Silencing）**：当 CI 生命周期为 `maintenance` 或 `retired` 时，告警打标 `suppressed_by_maintenance`，**不触发自愈策略也不报 ECC**；
     - **拓扑根因抑制（Root-Cause Suppression）**：借助 `ci_relations`（`connects` / `hosts`），当上游核心交换机或物理宿主机同时存在活跃严重告警时，自动标记下游虚拟机/终端的“失联类告警”为衍生告警，阻止误触发大量无意义自愈。

### 1.5 配置基线真实核查与快照 Diff
* **原型现状**：`probeBaselineActualValue` 在代码中对部分关键字硬编码返回。
* **生产设计**：
  - 按 `ci_types` 绑定只读基线检查模板（如 Linux 等保加固 Ansible check Playbook、Oracle 参数只读 SQL、交换机 `NETCONF get-config`）；
  - 每次巡检将配置摘要与快照文件存入 MinIO/归档目录，在前端展示真实的结构化配置差异（Diff）及合规得分趋势。

### 1.6 ECC 北向可靠投递（Transactional Outbox）与对账补偿
* **原型现状**：`eccMock.ts` 内存/单库模拟开关控制成功失败。
* **生产设计**：
  - 引入 **`outbox_events` 本地事务消息表**：告警上报、自动处置结果、失败通报均在同一数据库事务内写入 `ecc_reports` 与 `outbox_events`；
  - 后台调度器异步推送至真实 ECC 网关，失败按 `10s -> 30s -> 2m -> 10m -> 30m` 指数退避重试，连续超阈值转入人工补报列表；
  - 每日定时执行一次**全量对账任务**（对比前一日 `应发总量` 与 ECC 回执台账），确保不丢、不重、账实相符。

---

## 二、安全、并发与可运维性必须规避的 6 个坑

| 风险点 | 原型潜在隐患 | 生产必须采取的工程措施 |
| :--- | :--- | :--- |
| **1. 命令注入（RCE）** | `renderCommandWithContext` 字符串模板拼接预览 | Python 执行器**禁止使用 `shell=True` 或拼接 bash 命令**；所有参数必须作为 `ansible-runner` 的 `extravars` JSON 对象传递，且在 Java 侧先用 `ParamFieldSchema` 做白名单字符集正则校验（禁用 `; | & $ \` > <`） |
| **2. 审计链并发写竞争** | `appendAuditLog` 先查最新一条 `hash` 再插入，并发下会分叉断裂 | 方案 A：Java 层将审计写入投递至单分区 Kafka Topic / 单线程顺序落库写入器；方案 B：按元网格维度使用 PostgreSQL 序列 + 事务锁串行链式计算，并每小时异步签名生成批次 Merkle 根 |
| **3. 跨网格越权访问** | API 仅靠前端传入 `?gridId=` 过滤，未校验当前人是否有权看该网格 | Java 拦截器从 JWT/SecurityContext 读取当前用户的 `authorizedGridPrefixes`，在 MyBatis-Plus SQL 层面强制拼接网格范围拦截，前端传参超出授权范围直接返回 `403` |
| **4. 厂商接口限流雪崩** | 多线程并发直连华为 ManageOne / vCenter 拉指标触发账号封锁或流控 | 所有南向 Adapter 统一配置 **Redis 分布式令牌桶 + 本地短时缓存（如 30s）**，且将 Token/Session 刷新封装在独立互斥锁内避免并发重复登录踢出旧 Token |
| **5. 硬编码默认网格/常量** | 原型多处出现 `'GRD-META-SH-CORE-A1'`、`'GCC-GRID-01'` 兜底 | 生产代码**严禁硬编码默认网格 ID**；所有业务表写入必须显式解析并校验有效 `gridId`，缺失直接报 `400 Bad Request` |
| **6. 数据库连接池与大表膨胀** | 高频指标/日志/审计流水全塞进单表且无归档 | 时序指标强制进 VictoriaMetrics；`audit_logs`、`job_steps`、`ecc_reports`、`policy_hit_logs` 在 PostgreSQL 中**按月范围分区（Partition by Range）**，超 180 天冷分区支持自动转储归档 |

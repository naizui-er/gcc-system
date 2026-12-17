# 01. GCC（网格管控中心）系统总体架构与技术栈选型方案

> **选型定调**：
> - **前端**：**Vue 3 + TypeScript + Vite**（完全替换原 React 原型，保留原型的业务域划分、交互闭环与视觉规范）
> - **核心业务控制面**：**Java 17 LTS + Spring Boot 3 + Spring Security + MyBatis-Plus**（路线 C，满足高并发、企业级事务、信创生态最佳兼容性及等保/国密安全规范）
> - **南向自动化执行与厂商适配器层**：**Python 3.11+（FastAPI + Celery/Worker + ansible-runner + netmiko/ncclient）**
> - **目标容量**：单套系统支撑 **10,000+ 台受管资源（CI）**、**100万+ 指标点/分钟**、**1,000+ 告警事件/秒峰值削峰**，全栈具备**信创软硬件平替能力**。

---

## 一、总体分层技术架构

```text
┌────────────────────────────────────────────────────────────────────────────────────────┐
│                            用户终端 / ECC 总部监管网关 / 统一认证中心                      │
└───────────────┬──────────────────────────────────────────┬─────────────────────────────┘
                │ HTTPS / 国密 TLCP (SM2/SM3/SM4)           │ 北向 REST / Webhook (HMAC+mTLS)
┌───────────────▼──────────────────────────────────────────▼─────────────────────────────┐
│                    接入与安全网关层 (Nginx / Apache APISIX + 国密 SSL 模块)                │
│         统一 TLS 卸载 · IP 白名单 · API 限流 · JWT/OAuth2 校验 · 静态资源托管 (Vue 3)       │
└───────────────┬──────────────────────────────────────────┬─────────────────────────────┘
                │                                          │
┌───────────────▼──────────────────────────────────────────▼─────────────────────────────┐
│                   GCC 前端展现层 (Vue 3 + TS + Pinia + Element Plus + ECharts + VueFlow)  │
│  纳管范围总览 │ 工作台 │ 管(CMDB/发现/拓扑/基线/模型) │ 监(告警/阈值/ECC对账/采集)        │
│  控(策略/自愈/导接/工单/人工待办/作业) │ 维(一键运维/DAG编排/动作库) │ 审计 │ 权限中心      │
└───────────────┬────────────────────────────────────────────────────────────────────────┘
                │ REST API + SSE/WebSocket (实时作业日志/告警推送)
┌───────────────▼────────────────────────────────────────────────────────────────────────┐
│              GCC 核心控制面 (Java 17 + Spring Boot 3 模块化单体 / 可演进微服务)             │
│  ┌──────────────┐ ┌──────────────┐ ┌──────────────┐ ┌──────────────┐ ┌──────────────┐  │
│  │ IAM 权限中心  │ │ 网格与 CMDB   │ │ 监控与告警域  │ │ 控域与编排域  │ │ 防篡改审计域  │  │
│  │ RBAC/网格域   │ │ 模型/发现队列 │ │ 规则/收敛/对账 │ │ 策略/审批/DAG │ │ 国密SM3链式   │  │
│  │ 统一认证 SPI  │ │ 拓扑影响分析  │ │ 动态基线引擎  │ │ ECC工单双校验 │ │ 异步写队列    │  │
│  └──────┬───────┘ └──────┬───────┘ └──────┬───────┘ └──────┬───────┘ └──────┬───────┘  │
└─────────┼────────────────┼────────────────┼────────────────┼────────────────┼──────────┘
          │                │                │                │                │
┌─────────▼────────────────▼────────────────▼────────────────▼────────────────▼──────────┐
│                        高并发数据与消息中间件底座 (支持全信创平替)                          │
│  PostgreSQL 16 (主库/分区/JSONB) │ Redis 7 (互斥锁/缓存/限流) │ Kafka (告警/审计/任务削峰) │
│  VictoriaMetrics (百万级时序指标) │ MinIO/本地存储 (脚本包/配置快照/归档)                 │
└─────────┬──────────────────────────────────────────────────┬───────────────────────────┘
          │ Kafka Task Topic / gRPC-REST                     │ PromQL / Alertmanager / Zabbix API
┌─────────▼──────────────────────────────────────────────────▼───────────────────────────┐
│               自动化执行引擎与厂商平台适配层 (Python 3.11 + FastAPI + Worker)              │
│  ┌──────────────────────────────┐    ┌───────────────────────────────────────────────┐ │
│  │ 统一执行 Worker 集群           │    │ 标准化 Vendor Adapters (/adapter/v1/*)         │ │
│  │ · ansible-runner (SSH/带内)   │    │ · 新建网格原生适配器 (Zabbix/Prom/Redfish/LLDP) │ │
│  │ · ncclient/netmiko (NETCONF) │    │ · 华为 ManageOne (OC) / 铁信云 / 优云 / VMware │ │
│  │ · K8s Python Client          │    │ · 统一鉴权保活 / 限流退避 / 字段映射归一化      │ │
│  └──────────────┬───────────────┘    └───────────────────────┬───────────────────────┘ │
└─────────────────┼────────────────────────────────────────────┼─────────────────────────┘
                  │ 受控带内/带外通道 (跳板/SSH/NETCONF/Redfish)   │ 厂商北向 REST/Webhook/Kafka
┌─────────────────▼────────────────────────────────────────────▼─────────────────────────┐
│                    基础设施与纳管元网格资源 (物理机/BMC/交换机/VM/DB/K8s)                  │
└────────────────────────────────────────────────────────────────────────────────────────┘
```

### 架构核心原则
1. **模块化单体优先，按边界自然拆进程**：Java 控制面初期以**单工程多 Maven/Gradle 模块**（`gcc-iam`、`gcc-manage`、`gcc-monitor`、`gcc-control`、`gcc-studio`、`gcc-audit`、`gcc-ecc-gateway`）运行，无分布式事务负担，支持多实例无状态水平扩容；仅将**长耗时执行引擎**与**厂商 Adapter** 独立为 Python 进程集群。
2. **读写分离与流量削峰**：高频指标走 VictoriaMetrics、海量告警先入 Kafka 分区队列再由 Java 消费者异步收敛入 PG、实时日志走 Redis Pub/Sub → SSE 推流，保护 PostgreSQL 主库不被打垮。
3. **契约先行，执行隔离**：Java 层负责业务校验、权限/网格作用域判定、四眼审批、分布式锁与审计链；Python Worker 仅接收经过校验与签名下发的结构化执行指令，绝不直接向前端暴露脚本执行入口。

---

## 二、前后端与执行器详细技术栈选型

### 2.1 前端技术栈（Vue 3 完整替换方案）

| 技术维度 | 选型方案 | 选用理由与原型对照说明 |
| :--- | :--- | :--- |
| **核心框架** | **Vue 3.5+ (Composition API + `<script setup>`) + TypeScript 5.x** | 性能优异、生态成熟，国内政企前端团队上手成本最低，TypeScript 类型可直接复用原 `src/types/gcc.ts` |
| **构建工具** | **Vite 6+** | 极速冷启动，支持离线私有 npm 源打包，构建产物纯静态托管于 Nginx/APISIX |
| **路由与权限守卫** | **Vue Router 4** | 实现动态路由挂载、URL 级域切换（`/overview`、`/grid/:gridId/manage/cmdb` 等）与 `meta.permission` 路由拦截 |
| **状态管理** | **Pinia** | 管理登录态、权限点集合、当前选中元网格上下文、`killSwitch` 状态及全局字典缓存 |
| **UI 组件库** | **Element Plus**（或 **Naive UI**）+ **Tailwind CSS v4** | 强表格（虚拟滚动支持万级行展示）、树形控件、表单校验、抽屉/弹窗开箱即用，结合 Tailwind 保持原型紧凑工业风 |
| **异步数据管理** | **TanStack Vue Query**（或封装 Axios + 请求取消/重试） | 替代原型手写 `getCache`，支持 Token 自动续期、国密请求体加解密拦截器与错误码统一弹窗 |
| **图表与拓扑画布** | **ECharts 5/6** + **Vue Flow (`@vue-flow/core`)** + **Lucide Vue Next** | 直接对标原型的 ECharts 动态基线曲线与 `@xyflow/react` 拓扑/DAG 编排画布，零功能折损 |

### 2.2 核心后端技术栈（Java 路线 C）

| 技术维度 | 选型方案 | 选用理由（高压高并发 + 安全 + 信创） |
| :--- | :--- | :--- |
| **JDK 运行时** | **Java 17 LTS**（OpenJDK 17 / 生产可平替 **毕昇 JDK 17 / 龙芯 JDK**） | **Spring Boot 3 官方稳定基线**，对信创中间件（东方通/宝兰德/达梦/金仓）与国密 SDK 兼容性最佳；配合 G1GC 与有界异步线程池支撑高并发 |
| **核心框架** | **Spring Boot 3.3+ / Spring Framework 6** | 稳定可靠的工业标准，生态完备，方便集成 Prometheus Micrometer 监控指标与优雅启停 |
| **安全与认证** | **Spring Security 6 + OAuth2 Client/Resource Server + BouncyCastle (SM2/SM3/SM4)** | 原生支持本地认证与企业统一认证中心（OIDC/OAuth2/SAML/自定义 SPI）双模切换；结合 BouncyCastle 国密套件实现 SM2/SM3/SM4 |
| **ORM 与数据访问** | **MyBatis-Plus 3.5+ + HikariCP + Flyway** | MyBatis-Plus 精确控制复杂 SQL（5 级网格递归 CTE、拓扑影响分析、批量 upsert）；Flyway 管理版本化 DDL 迁移 |
| **高并发与异步** | **Redisson + Spring Kafka + Caffeine 本地二级缓存** | Caffeine 缓存角色权限/模型 Schema/网格树；Redisson 提供 CI 级分布式互斥锁与限流；Kafka 承接告警与执行回执削峰 |
| **接口规范** | **SpringDoc OpenAPI 3 + Bean Validation (`@Valid`)** | 自动校验入参并联动生成 Swagger/OpenAPI 文档；结合 JSON Schema 验证器实现 `ActionItem.paramSchema` 服务端强校验 |
| **调度与任务** | **XXL-JOB（或 PowerJob / Spring Quartz 集群）** | 负责定时基线巡检、ECC 断网定时补报、动态基线夜间重算、CMDB 失联设备老化清理 |

### 2.3 南向执行器与厂商适配层技术栈（Python）

| 技术维度 | 选型方案 | 选用理由 |
| :--- | :--- | :--- |
| **服务框架** | **Python 3.11+ + FastAPI + Pydantic v2 + Uvicorn** | 轻量高性能异步接口，与 Java 控制面通过内网 mTLS/HMAC REST + Kafka 通信 |
| **带内主机执行** | **ansible-runner**（嵌入式库调用，非命令行拼接） | 原生 Python 接口，支持实时事件回调（逐 Task 输出结构化 JSON），直接映射到 GCC `JobStep[]` |
| **网络设备执行** | **Netmiko + ncclient (NETCONF/YANG)** | 覆盖华为/华三/锐捷/思科交换机 SSH 与 NETCONF 协议配置下发、光衰与端口检查 |
| **硬件带外与云生态** | **python-redfish / pyghmi (IPMI) / openstacksdk / pyVmomi** | 极低成本对接新建网格物理机带外 BMC 与既有厂商（铁信云 OpenStack、VMware vCenter） |

---

## 三、全栈信创（国产化）可替代性矩阵

所有组件均采用**标准协议解耦**，确保测试期使用成熟开源版本、生产/信创交付期可按项目要求逐层平滑替换为国产信创产品，无需重构业务代码：

| 技术层级 | 开源基准选型（推荐测试/通用） | 国产信创平替方案 | 架构防绑定与平滑替换设计 |
| :--- | :--- | :--- | :--- |
| **CPU 与服务器** | x86_64 | 鲲鹏 920 (ARM64) / 海光 (x86) / 飞腾 | 构建 x86_64 & ARM64 多架构容器镜像；Java/Python/Vue 无平台原生硬依赖 |
| **操作系统** | Ubuntu 22.04 / Rocky 9 | **银河麒麟 V10 (Kylin)** / **统信 UOS** / **openEuler 22.03** | 全部服务与中间件容器化或采用标准 systemd 单元部署，不依赖特定发行版私包 |
| **JDK** | Eclipse Temurin OpenJDK 17 | **华为毕昇 JDK 17** / **阿里 Dragonwell 17** | 严格遵循标准 Java SE 17 API，不调用 `sun.misc.Unsafe` 私有接口 |
| **核心关系库** | **PostgreSQL 16** | **openGauss** / **人大金仓 KingbaseES (PG模式)** / **达梦 DM8** | SQL 避免 PG 独有冷门语法；JSON 字段统一封装 TypeHandler；Flyway 按方言目录隔离少量差异 DDL |
| **缓存与锁** | **Redis 7** | **东方通 TongRDS** / **宝兰德 BES Cache** / **Valkey** | 仅使用标准 RESP 协议与 Lua 锁语义（Redisson 原生兼容 TongRDS/Valkey） |
| **消息队列** | **Apache Kafka (KRaft)** | **东方通 TongLINK/Q** / **Apache RocketMQ** | Java 侧抽象 `EventBusPublisher` / `Consumer` 接口，底层可切换 Kafka 或 RocketMQ/TongLINK |
| **时序数据库** | **VictoriaMetrics** / Prometheus | **TDengine** / **GreptimeDB** / 华为云原生时序适配 | 通过统一 `TimeSeriesClient` 接口封装 PromQL 查询，不让业务层直接拼接专有查询语言 |
| **Web 与 API 网关** | **Nginx / Apache APISIX** | **东方通 TongHttpServer** / **宝兰德 WebServer** / **APISIX 国密版** | 国密证书与反向代理配置外置化；核心认证与限流逻辑保留在网关插件与 Spring Security 双层 |
| **密码算法** | OpenSSL + BouncyCastle | **国密 SM2 / SM3 / SM4**（硬件密码机 HSM / 软国密库 `GmSSL` / `Tongsuo`） | 在 Java 层定义 `CryptoProvider` 抽象接口，支持软件国密与密码机 SDF/PKCS#11 切换 |

---

## 四、高压高并发关键架构保障设计

1. **万台资产与采集防雪崩**：
   - 10,000 台设备按元网格（`meta_grid`）与 `shardKey` 分片，由多个 Zabbix Proxy / Prometheus Agent 边缘采集；GCC 不直接对 10,000 台设备同步轮询，而是通过适配器和时序库聚合拉取。
2. **告警风暴（1,000+ 条/秒）削峰与合并**：
   - 告警接入接口 `/api/monitor/alarms/ingest` 接收后**仅做基础签名与 Schema 校验即刻投递 Kafka `gcc.alarm.ingest` Topic 并返回 `202 Accepted`**；
   - 后端消费者按 `fingerprint` 分区路由（保证同一设备同一指标告警顺序处理），在 Redis 滑动窗口聚合计数后批量刷新 PostgreSQL，避免单行并发更新产生锁等待。
3. **写操作防并发与防双脑**：
   - 所有针对 CI 的变更作业在进入执行队列前，必须在 Redis 获取 `lock:ci:{ciId}` 互斥锁（TTL + 看门狗续期）；拿不到锁立即按规范返回 `ERR_BUSY`。
4. **有界异步线程池 + 非阻塞客户端与背压控制**：
   - 针对外部 Adapter、ECC 上报、SSE 推送分别配置隔离的 `ThreadPoolTaskExecutor`（有界队列 + `CallerRunsPolicy`/降级拒绝），并采用 Apache HttpClient 5 连接池或 `WebClient` 避免阻塞 Web 容器主线程；JVM 启用 G1GC（`-XX:+UseG1GC -XX:MaxGCPauseMillis=100`）；
   - 针对有限流限制的外部平台（如华为 ManageOne 数据集接口 30 次/分钟），在 Adapter 入口配置 Redis 令牌桶限流与本地缓存，防止触发厂商熔断。
5. **前端万级数据渲染性能**：
   - CMDB 列表与拓扑视图默认按“当前选中元网格”分页/懒加载；表格启用虚拟滚动，拓扑图超过 150 节点时自动按“业务系统 / 设备大类”聚合展开。

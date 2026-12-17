# GCC（网格管控中心）统一数据与接口标准及厂商平台适配方案

> **适用范围**：本规范基于当前 GCC 高保真原型（涵盖「管、监、控、维、审」五大域及多级网格体系）编制，面向两类建设场景：
> 1. **新建网格（Newborn Grid）**：网格内尚未采购外部云管/运维厂商产品，直接按 GCC 统一标准与开源基准套件落地；
> 2. **既有网格（Legacy Grid）**：既有信息资源组内已采购部署外部厂商产品，目前已明确包括 **华为 ManageOne、铁信云、广通优云（UYUN）、VMware 相关云管理平台（vCenter / Aria Operations）**。

---

## 第一章 现有讨论合理性评估

### 1.1 总体结论
当前“以 GCC 原型为基础梳理各模块数据与接口标准、并调研市面上成熟商用产品底层开源生态以求最大公约数”的思路**方向高度正确、工程落地性强**。将外部厂商接入统一收敛到行业事实标准之上，可以避免后期每引入一家厂商就重写一套逻辑，显著降低多网格纳管成本。

### 1.2 合理性依据
1. **精准切分了“新建”与“既有”两类建设模式**  
   新建网格无历史包袱，适合由 GCC 直接下发标准化采集与自动化底座，一步到位实现全功能闭环；既有网格存在沉没成本与生产稳定性要求，必须走“存量低侵入纳管 + 能力渐进拉齐”路线，不能要求现有厂商推倒重构。
2. **以“主流开源底座与事实标准”作为接口最大公约数**  
   调研表明，国内主流商用云管与运维平台（华为 ManageOne、铁信云、广通优云等）虽上层产品形态各异，但底层几乎都构建或深度兼容于 **OpenStack、Prometheus（OpenMetrics）、Zabbix、Ansible、SNMP/Redfish/NETCONF、OpenAPI/Webhook**。基于这些共性标准制定 GCC 南北向规范，厂商甚至无需改动核心代码，通过配置 Webhook 模板或编写轻量级适配器（Adapter）即可快速接入。
3. **依托 GCC 原型反推契约，边界清晰可控**  
   当前 GCC 原型已跑通核心业务闭环，并在模型与规则引擎（`src/types/gcc.ts`、`server/db.ts`、`server/engine/rules.ts`）中固化了关键约束：例如 CMDB 属性的 `collectMode: auto/manual` 读写分离、网格能力画像（`GridCapabilityProfile`）、动作参数 Schema 校验、ECC 两级校验与 11 个标准拒绝原因码（`EccReasonCode`）、单次自愈核验失败不自动重试等。以原型数据结构为基础进行标准定型，能保证接口规范“拿来即可编码落地”。

### 1.3 必须提前规避的 3 个工程陷阱
仅讨论“底层开源同源”和“梳理字段”还不足以直接落地，方案设计必须显式解决以下三个陷阱：

1. **陷阱一：认为“开源底层相同 = 对外接口可直接通用”**  
   各厂商在开源项目之上均做了大量对象模型、主键体系和枚举封装。例如：华为 ManageOne 使用 `X-Auth-Token` 与 `/rest/cmdb/v1/instances/{className}`、性能数据集有 `30次/分钟` 流控；VMware 使用 `MOID` 与 `suite-api`；广通优云采用自定义 CI 模型；铁信云沿用 OpenStack `UUID`。**不能要求所有厂商原生接口直接 1:1 对齐 GCC，必须设立「GCC 标准契约 + 厂商适配器（Adapter）」中间层完成协议转换与字段映射。**
2. **陷阱二：对所有接入平台实行“全量刚性一刀切”**  
   不同产品能力重心差异显著：VMware/ManageOne 强于 IaaS 与虚拟化监控，但未必覆盖业务中间件或信创 OS 基线加固；广通优云强于 CMDB 与通用自动化编排，但本身不负责虚拟化调度。若强制要求所有厂商一次性交付全部“管、监、控、维”接口，项目初期将很难推进。必须采用 **L1/L2/L3 能力分级接入 + 动态能力声明机制**。
3. **陷阱三：只关注“数据接入（读）”，忽略“控制权边界与安全幂等（写）”**  
   GCC 与底层厂商平台（如 ManageOne、铁信云、VMware）在执行层若边界不清，极易出现双头管控冲突（Split-Brain）。必须明确：**IaaS 资源供给（虚拟机创建/销毁/扩缩容/计费）保留在厂商云管内部；GCC 聚焦统一观测、跨层拓扑、合规基线、标准化运维诊断/自愈/切流编排及不可篡改审计**，并对写接口强制要求幂等键、变更窗口与单次执行核验。

---

## 第二章 业界开源标准与四大既有厂商平台调研

### 2.1 行业通用开源底座与事实标准矩阵

| 运维领域 | 行业主流开源项目底座 | 国际 / 行业事实标准协议 | 标准接口与数据交换形态 |
| :--- | :--- | :--- | :--- |
| **资源发现与 CMDB** | NetBox、OpsAny、Veops-CMDB、LLDPd | **DMTF Redfish**（带外硬件）、**SNMPv3 / LLDP / NETCONF(YANG)**（网络）、ITIL v4 配置项模型 | RESTful JSON、SNMP MIB、YANG XML/JSON |
| **IaaS / 虚拟化底座** | **OpenStack**（Keystone/Nova/Neutron/Cinder）、KVM/libvirt、Ceph、Kubernetes | OpenStack REST API、OCI / Kubernetes Resource API | Keystone Token + REST JSON、K8s Watch API |
| **监控指标采集** | **Prometheus**、**Zabbix**、Telegraf、VictoriaMetrics | **CNCF OpenMetrics**、**OpenTelemetry (OTLP)**、JMX | `/metrics` 文本采集端点、PromQL HTTP API、Zabbix JSON-RPC |
| **告警事件总线** | **Alertmanager**、Zabbix Trigger、ElastAlert | **CNCF CloudEvents**、SNMP Trap (v2c/v3)、Syslog (RFC 5424) | **HTTP Webhook (JSON POST)**、Kafka 消息订阅 |
| **自动化与动作编排** | **Ansible / AWX**、SaltStack、Rundeck | **OpenAPI 3.0 + JSON Schema**（动作参数契约） | AWX REST API、Salt API、受控 SSH / Netmiko |

---

### 2.2 四大既有厂商平台调研详析

#### 1. 华为 ManageOne（Huawei Cloud Stack 统一云管平台）
* **技术底座与开源渊源**：  
  底层核心 IaaS 基于 **FusionSphere OpenStack**（华为基于开源 OpenStack 加固的企业级云操作系统，兼容 KVM、异构虚拟化及全栈信创硬件），由 **Service OM** 管理单个资源池，向上汇总至 **ManageOne**。ManageOne 自身分为 **运营面（SC）** 与 **运维面（OC, Operations Center）**，运维侧内置兼容 **RESTful OpenAPI、SNMP、Syslog、Kafka** 及 **AutoOps（集成 Ansible 引擎）** 等能力。
* **支持的运维能力**：
  * **双层 CMDB 资源管理**：区分 **系统资源（SYS）**（物理服务器、存储、交换机、宿主机及物理拓扑）与 **租户资源（VDC/Cloud）**（VDC/Project 组织、ECS、EVS、VPC 及逻辑拓扑）。
  * **集中监控与性能数据集**：涵盖物理硬件、虚拟化层及云服务的多维度指标，支持按数据集聚合查询（avg/max/sum）。
  * **集中告警管理**：支持硬件、虚拟化、PaaS 层实时/历史告警，原生采用 **严重（Critical）/ 重要（Major）/ 次要（Minor）/ 提示（Warning）** 四级告警体系。
  * **AutoOps 自动化运维**：支持作业编排、脚本/Ansible Playbook 执行、基于 Webhook 事件触发故障自愈编排。
* **对外提供的核心接口与集成方式**：
  * **统一鉴权**：`PUT/POST /rest/plat/smapp/v1/oauth/token` 获取 `X-Auth-Token`（注意：OC 运维面与 SC 运营面账号及 Token 体系严格隔离，接入运维能力必须对接 OC 网关）。
  * **CMDB 资源查询**：`GET /rest/cmdb/v1/instances/{className}`（系统资源模型）与 `GET /rest/tenant-resource/v1/instances/{class-name}`（租户资源模型）。
  * **告警集成**：拉取接口 `GET /rest/fault/v1/current-alarms`；主动推送支持运维面 GUI 配置 **告警订阅（Webhook 推送）**、**SNMP Trap** 及 **Kafka** 实时事件流。
  * **性能指标采集**：数据分析数据集接口 `POST /rest/analysis/v1/datasets/{dataSet}` 或 Kafka 高吞吐订阅（需注意流控限制：部分数据集接口限制约 30 次/分钟，且单次“对象数 × 指标数”通常 ≤ 100）。
  * **审计日志外发**：支持通过 **Syslog** 向外部 SIEM/审计平台实时转发操作与安全日志。

#### 2. 铁信云（铁路行业专有云平台）
* **技术底座与开源渊源**：  
  以开源 **OpenStack**（Nova/Neutron/Cinder/Keystone）与 **KVM / Ceph / Kubernetes** 为云操作系统底座，并深度融合国产信创芯片（鲲鹏/海光）与操作系统（银河麒麟/欧拉）。在运维监控层面，行业标准实践普遍采用 **Zabbix（物理机/网络设备/传统主机）+ Prometheus（云平台组件/容器/K8s）+ Ansible（批量配置与自愈）** 的开源组合。
* **支持的运维能力**：
  * 虚拟化与云资源池调度（租户、云主机、云盘、虚拟网络生命周期管理）；
  * 基础设施与云组件四类数据采集（配置、性能监控、系统/数据库日志、I/O 与中断事件）；
  * 面向核心系统的同城/异地容灾状态观测与故障告警。
* **对外提供的核心接口与集成方式**：
  * **资源与拓扑**：遵循 **OpenStack 标准 REST API**（Keystone 鉴权获取 Token 后调用 Nova/Neutron/Cinder），或由其配套 CMP 门户提供 REST 聚合接口。
  * **监控与告警**：通过 **Zabbix JSON-RPC API / Media Type Webhook** 与 **Prometheus HTTP API / Alertmanager Webhook** 对外输出指标和告警事件。

#### 3. 广通优云（UYUN，平台级数字运维中台）
* **技术底座与开源渊源**：  
  采用“**运维 PaaS 支撑平台 + 运维 SaaS 应用场景**”的双层中台架构。虽核心引擎为商业自研，但底层与生态**高度拥抱开源事实标准**：监控采集兼容 **Prometheus、Zabbix、SNMP**，自动化执行兼容 **Ansible、SaltStack**，对外全量通过 **API 网关（OpenAPI）+ 事件总线（Webhook）** 开放能力。
* **支持的运维能力**：
  * **弹性 CMDB**：支持自定义模型、自动发现探针、业务视角拓扑关系管理与变更推送；
  * **监控中心与 AIOps 告警**：多源异构告警接入、降噪收敛、拓扑根因定位、动态阈值；
  * **自动化操作中心 & ITSM**：可视化流程编排、批量作业执行、与工单流程联动的合规变更闭环。
* **对外提供的核心接口与集成方式**：
  * **OpenAPI 网关**：标准 RESTful API，支持 CMDB 资源模型与实例读写、告警事件查询/认领/关闭、自动化作业触发与状态回查；
  * **事件驱动 Webhook**：支持在 CMDB 变更、告警触发/收敛后通过 HTTP Webhook 主动向第三方平台推送标准 JSON 事件。

#### 4. VMware 相关云管理平台（vCenter / Aria Operations / Aria Automation）
* **技术底座与开源渊源**：  
  全商业化闭源虚拟化与 SDDC 体系，但北向生态已全面标准化：废弃早期繁重的 SOAP SDK，转向 **RESTful JSON API**，并在可观测性上提供官方 **OpenMetrics/Prometheus** 适配能力。
* **支持的运维能力**：
  * **vCenter Server**：数据中心、Cluster、ESXi 宿主机、VM、Datastore、分布式交换机的库存管理、快照、vMotion 调度；
  * **Aria Operations（原 vROps）**：多 vCenter 统一监控、容量/健康度评分、性能时序指标、内置症状（Symptom）与根因告警；
  * **Aria Automation / Orchestrator**：基础架构编排与自助审批流程。
* **对外提供的核心接口与集成方式**：
  * **vCenter REST API**：`POST /rest/com/vmware/cis/session` 鉴权，通过 `/rest/vcenter/vm`、`/host`、`/datastore` 拉取清单与状态；
  * **Aria Operations `suite-api`**：`GET /suite-api/api/resources`（资源与拓扑关系）、`GET /suite-api/api/resources/{id}/metrics`（时序指标）；
  * **Prometheus 指标接入**：通过官方 **Management Pack for Prometheus** 直接暴露 `/metrics` OpenMetrics 端点供抓取；
  * **告警推送**：Aria Operations 内置 **Webhook Notification Plugin**，支持直接配置自定义 JSON Payload 模板实时推送触发/恢复告警。

---

### 2.3 四大厂商平台能力与接口横向对比

| 对比维度 | 华为 ManageOne (OC) | 铁信云 | 广通优云 (UYUN) | VMware (vCenter / Aria Ops) |
| :--- | :--- | :--- | :--- | :--- |
| **底层核心底座** | FusionSphere OpenStack + Service OM | OpenStack + KVM/Ceph + Zabbix/Prom | 自研运维 PaaS + 集成 Prom/Zabbix/Ansible | 闭源 ESXi + vCenter + Aria 套件 |
| **鉴权机制** | OC 独立 `X-Auth-Token` (`/oauth/token`) | OpenStack Keystone Token + 监控 API Key | OpenAPI Key / OAuth2 Token | Session ID (`/cis/session`) / Aria Token |
| **资源主键体系** | CMDB 实例 ID + OpenStack UUID | OpenStack UUID / Zabbix HostID | UYUN CI ID | MOID (`vm-102`) / Resource UUID |
| **告警等级体系** | 严重 / 重要 / 次要 / 提示（4级） | 依赖 Zabbix(0~5) / Alertmanager 标签 | 严重 / 重要 / 次要 / 提醒（4级） | CRITICAL / IMMEDIATE / WARNING / INFO |
| **CMDB 同步能力** | 强（SYS + VDC 双层 REST 接口） | 中（OpenStack 资源清单+手工台账） | 极强（弹性模型 + 自动发现 + 变更推送） | 强（仅限虚拟化层主机/VM/存储/网络） |
| **性能指标开放** | Dataset REST API（有限流）+ Kafka | PromQL HTTP API / Zabbix API | OpenAPI 指标查询 | `suite-api` / OpenMetrics `/metrics` |
| **自动化执行能力** | AutoOps（支持 Ansible/脚本编排） | Ansible / OpenStack 操作 API | 强（作业中心 + 编排 + 审批闭环） | 仅虚拟化层编排（缺乏 OS/DB 内部运维） |
| **关键适配约束** | OC/SC 隔离；数据集接口有 QPS/批量限制 | 需分别适配 IaaS API 与开源监控组件 | 接口最接近 GCC，适配工作量最小 | 缺失应用/数据库内部自愈，需配合 Agent |

---

## 第三章 基于当前 GCC 原型的五大模块数据与接口标准

为确保不同厂商平台与新建网格均能以同一套语义接入 GCC，以下直接对齐当前 GCC 原型数据库（`server/db.ts`）与核心类型定义（`src/types/gcc.ts`），制定五大模块统一数据与接口规范，并标注**原型需增量补充的契约字段**。

### 3.1 网格注册与能力声明标准（Grid & Adapter Manifest）
对应原型表：`grids`；类型：`GridNode`、`GridCapabilityProfile`。

1. **标准字段要求**：
   * 基础层级字段：`gridId`、`parentId`、`level`（固定枚举：`region | datacenter | room | zone | meta_grid`）、`name`、`code`、`responsibleUnit`。
   * **新增接入模式与能力声明字段（建议补充至 `grids` 或独立 `grid_adapters` 表）**：
     * `gridMode`: `newborn`（新建无外部厂商网格） | `legacy`（既有已采购厂商网格）
     * `vendorPlatform`: `gcc_native | huawei_manageone | tiexin_cloud | uyun | vmware_aria | custom`
     * `capabilityLevel`: `L1`（资产+告警只读） | `L2`（+指标+只读诊断） | `L3`（+受控变更+自愈闭环）
     * `adapterEndpoint`: 适配器服务地址或采集代理标识
     * `declaredTypes`: 该网格声明支持的 CI 类型编码列表
     * `declaredActions`: 该网格声明可执行的能力动作 ID 列表
2. **动态裁剪约束**：  
   GCC 门户卡片（`apps`）、策略引擎（`policies`）与采集任务（`collect_tasks`）继续沿用原型 `isCapabilityCompatibleWithGrid` 逻辑——**网格声明具备什么能力，前端与策略层就只开放对应能力，未接入能力自动屏蔽，避免误触发报错。**

---

### 3.2 CMDB 资源、模型、拓扑与基线标准（Manage Domain）
对应原型表：`ci_types`、`cis`、`ci_relations`、`discovery_queue`、`config_baselines`；类型：`CiItem`、`CiTypeModel`、`CiRelation`。

#### 1. 统一资源分类编码（8 大标准 `typeCode`）
所有外部厂商资源进入 GCC 必须映射到以下标准编码之一（新增品类需通过 `POST /api/manage/models` 注册）：

| GCC 标准 `typeCode` | 中文名称 | ManageOne 模型映射示例 | 铁信云/OpenStack 映射 | VMware 映射 | 广通优云映射 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `physical_server` | 物理服务器 | `SYS_Server` / `BMS` | BareMetal / Hypervisor Node | `HostSystem` (ESXi) | 物理服务器模型 |
| `vm` | 虚拟机 | `CLOUD_VM` (ECS) | `Nova Instance` | `VirtualMachine` | 云主机/虚拟机模型 |
| `network_switch` | 网络设备 | `SYS_Switch` / `SYS_Router` | 物理交换机(SNMP/LLDP) | `DistributedVirtualSwitch` | 交换机/网络设备 |
| `db_instance` | 数据库实例 | `RDS` / GaussDB 实例 | 数据库节点 | Guest OS 内探针补齐 | 数据库实例模型 |
| `middleware` | 中间件 | `DMS` / `DCS` / PaaS 组件 | 中间件节点 | Guest OS 内探针补齐 | 中间件模型 |
| `storage` | 存储设备 | `SYS_Storage` / `EVS` Pool | `Ceph` / `Cinder` Pool | `Datastore` | 存储阵列模型 |
| `security` | 安全设备 | `CFW` / `WAF` / 边界防火墙 | 安全网关 / 堡垒机 | NSX Edge / 防火墙 | 安全设备模型 |
| `k8s_workload` | 容器工作负载 | `CCE` Workload / Pod | K8s Deployment / StatefulSet | Tanzu / K8s Workload | 容器工作负载 |

#### 2. CI 核心字段与跨平台主键映射规范
* **外部主键映射（建议在 `cis` 表补充）**：
  * `externalSource`: 来源厂商标识（如 `huawei_manageone`）
  * `externalId`: 源平台唯一对象 ID（如 ManageOne `id`、VMware `MOID`、OpenStack `UUID`）
  * 以 `(external_source, external_id)` 建立唯一索引，防止多次同步产生重复 CI 或覆盖其他厂商资产。
* **核心必填字段**：`ciId`、`name`、`typeCode`、`ip`、`room`、`bizSystem`、`platform`、`status`（`active | maintenance | manual_locked | retired`）、`owner`、`gridId`、`lastCollectAt`。
* **读写权分离强约束（沿用原型 `collectMode`）**：
  * `collectMode: 'auto'` 属性（如 `serialNumber`、`inbandIp`、`cpuCores`、`memoryGb`、`osModel`、`hypervisor` 等）：**仅允许由探针或厂商 Adapter 同步刷新，GCC 页面禁止人工篡改非空值**（与 `server/engine/rules.ts` 中 `validateCiAttributeEdit` 一致）；
  * `collectMode: 'manual'` 属性（如原型 `COMMON_CI_ATTR_FIELDS` 中的 `deviceCode`、`cabinet`、`uRange`、`resourceClass`、`respOrg`、`warrantyStart/End`、`cpuXinchuang`/`osXinchuang` 信创标识、`integrator`、`serviceVendor` 等管理资产台账字段）：**由 GCC 统一维护与审计**，不受厂商缺省值覆盖。

#### 3. 不静默入库与拓扑关系标准
* **准入队列**：外部 Adapter 发现的新资源不得直接 `INSERT` 进 `cis`，须统一写入 `POST /api/manage/discovery/ingest` 进入 `discovery_queue`（待确认队列），补全机房、业务系统、责任人及模型必填项后确认入库。
* **拓扑关系枚举**：统一收敛为 5 种标准有向关系：`connects`（网络连接）、`hosts`（承载/宿主机→虚机）、`depends_on`（应用依赖）、`replicates_to`（主备复制）、`belongs_to`（归属集群/存储池）。
* **CMDB 增量拉取协议（Adapter 需实现）**：
  ```http
  GET /adapter/v1/cmdb/cis?updatedAfter=2026-12-14T00:00:00Z&cursor=&limit=200
  ```
  返回统一分页结构 `{ items: StandardCiPayload[], relations: StandardRelationPayload[], nextCursor: string | null, hasMore: boolean }`。

---

### 3.3 监控指标与统一告警中心标准（Monitor Domain）
对应原型表：`collect_tasks`、`threshold_rules`、`alarms`、`ecc_reports`；类型：`AlarmItem`、`MetricPoint`、`EccReportRecord`。

#### 1. 统一告警接入契约（`POST /api/monitor/alarms/ingest`）
无论厂商原生使用 Webhook 推送还是由 Adapter 轮询转换（如调用 ManageOne `/rest/fault/v1/current-alarms`），进入 GCC 告警中心的数据必须符合以下标准 JSON 契约：

```json
{
  "externalSource": "huawei_manageone",
  "externalAlarmId": "MO-ALM-20261214-0091",
  "fingerprint": "fp-manageone-10.20.1.15-cpu_used_percent",
  "gridId": "GRD-META-SH-CORE-A1",
  "ciRef": {
    "externalId": "ecs-uuid-9821a",
    "ciIp": "10.20.1.15",
    "ciName": "ecs-pay-app-01",
    "typeCode": "vm"
  },
  "level": "major",
  "status": "firing",
  "title": "虚拟机 CPU 利用率持续超阈值",
  "description": "ManageOne 监测到目标连续 3 个周期 CPU 利用率超过 85%",
  "metricName": "cpu_used_percent",
  "metricValue": 91.4,
  "threshold": 85.0,
  "occurredAt": "2026-12-14T08:15:00Z",
  "rawPayload": {}
}
```

#### 2. 跨厂商告警等级与状态归一化映射表

| GCC 标准 `level` | 语义说明 | 华为 ManageOne | VMware Aria Ops | Zabbix | Prometheus / 广通优云 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `critical` | 严重/业务中断 | `Critical` (严重 / 1) | `CRITICAL` | `5` (Disaster) | `critical` / 严重 |
| `major` | 重要/性能严重降级 | `Major` (重要 / 2) | `IMMEDIATE` | `4` (High) | `major` / `error` / 重要 |
| `minor` | 次要/亚健康告警 | `Minor` (次要 / 3) | `WARNING` | `3` (Average) | `minor` / 次要 |
| `warning` | 提示/预警信息 | `Warning` (提示 / 4) | `INFO` | `1~2` (Info/Warning) | `warning` / `info` / 提示 |

* **收敛与状态机**：相同 `fingerprint` 的活跃告警在 GCC 中自动归并，累加 `occurCount` / `convergedCount` 并刷新 `lastAt`；当源端推送 `status: "resolved"` 时，若未处于人工接管锁定态，自动流转为 `recovered` 并同步通知 ECC。

#### 3. 统一指标查询标准（兼容 OpenMetrics / PromQL）
* Adapter 对外暴露：`GET /adapter/v1/metrics/query_range?externalId={id}&metric={stdMetric}&start={iso}&end={iso}&step=3600s`
* 标准指标命名对齐建议：`cpu_used_percent`、`mem_used_percent`、`disk_used_percent`、`port_util_percent`、`net_drop_rate`、`db_conn_usage_percent`、`db_repl_lag_sec`。
* 固定业务高峰窗口阈值与智能学习基线（`baseline`、`threshold`、`fixedWindowThreshold`）由 GCC 统一计算叠加（对应原型 `GET /api/monitor/metrics/:ciId`），不要求外部厂商实现相同算法。

#### 4. ECC 北向联动标准
* 所有高优先级或符合条件的告警，均由 GCC 统一按原型的标准报文结构上报 **ECC 监管网关**，并写入 `ecc_reports` 对账台账，确保跨网格上报口径一致且支持断网自动进失败队列一键补报。

---

### 3.4 自动化动作、编排与控域工单标准（Control & Studio Domain）
对应原型表：`actions`、`apps`、`policies`、`ecc_tickets`、`jobs`、`job_steps`、`manual_tasks`。

#### 1. 动作能力注册与 JSON Schema 规范
厂商接入自动化能力时，必须按 GCC `ActionItem` 规范向动作库注册元数据：
* **核心标识**：`actionId`、`name`、`category`、`version`（语义化版本，供工单严格比对）。
* **实现通道枚举（`implType`）**：
  * `script`：受控带内脚本（Ansible Playbook / SSH 白名单命令 / Agent）；
  * `api`：设备或中台 REST/NETCONF 接口（如广通优云 OpenAPI、交换机 NETCONF）；
  * `platform_rpc`：云管北向平台动作（如 ManageOne AutoOps、VMware vCenter 快照/重启、铁信云实例运维）。
* **参数契约（`paramSchema`）**：采用原型 `ParamFieldSchema`（本质为表单可渲染的 JSON Schema 子集），明确 `key`、`label`、`type (select|radio|multiselect|number|slider|boolean|text|ci_ref|time)`、`required`、`min/max`、`options`、`defaultValue`。
* **安全属性**：`whitelistTypes`（允许作用的 CI 类型）、`supportedVendors`（适配厂商标签）、`riskLevel (low | medium | high)`、`rollbackActionId`（高/中风险推荐声明回滚动作）。

#### 2. 控域边界红线与两级校验机制
* **边界红线**：沿用原型 `DISALLOWED_PROVISIONING_TYPES`，**严禁 GCC 北向或自动化通道接收 `vm_create`、`vm_clone`、`vm_delete`、`quota_change`、`service_catalog`、`billing` 等资源供给/计费指令**。此类动作由租户直接在 ManageOne 运营面（SC）、铁信云自服务门户或 vCenter 完成，新建后通过 CMDB 同步进入 GCC 纳管。
* **统一执行下发接口（Adapter 需实现 `L2/L3`）**：
  ```http
  POST /adapter/v1/actions/execute
  X-Idempotency-Key: IDEM-TICKET-20261214-001
  ```
  请求体包含：`{ jobId, actionId, version, externalId, ciIp, params, timeoutSec }`。
* **标准拒绝原因码（沿用原型 11 项 `EccReasonCode`）**：  
  `ERR_TYPE_NOT_ALLOWED`、`ERR_ACTION_NOT_FOUND`、`ERR_ACTION_VERSION_MISMATCH`、`ERR_TARGET_NOT_IN_SCOPE`、`ERR_PARAM_SCHEMA`、`ERR_PERMISSION`、`ERR_WINDOW_CLOSED`、`ERR_BUSY`、`ERR_IDEMPOTENT_DUPLICATE`、`ERR_VERIFY_FAILED`、`ERR_PLATFORM_UNSUPPORTED`。

#### 3. 作业回执与“单次自愈不重试”底线
* Adapter 同步或异步回调 GCC 时，必须返回标准 `JobStep[]` 明细（含每步 `seq`、`renderedCmd` 脱敏命令/API 摘要、`output` 标准输出、`durationMs`、`status`）。
* **单次执行强约束**：任何策略自愈动作仅执行 **1 次**，随后由 GCC 回读监控指标进行后置核验（`verifyStatus`）。若核验未达标，立即将关联 CI 置为 `manual_locked` 并转 `manual_tasks` 人工待办，**禁止厂商侧或适配器自行循环重试**。

---

### 3.5 操作审计标准（Audit Domain）
对应原型表：`audit_logs`；响应体：`AuditTraceResponse`。
* 所有通过 Adapter 执行的写入/变更类作业，回执必须附带：`operator`（触发人/策略/ECC）、`sourceRole`、`target`、`beforeVal`、`afterVal`、`result (success|rejected|failed)` 及完整 `steps` 日志。
* 由 GCC 统一计算防篡改链式摘要（`prevHash -> hash`），外部平台如 ManageOne 的本地操作审计可通过 Syslog 辅助归集关联。

---

## 第四章 “新建网格 vs 既有网格”双模接入落地方案

### 4.1 总体接入架构

```text
                      ┌──────────────────────────────────────┐
                      │      ECC 总部监管与工单协同网关        │
                      │  (标准告警/结果上报 · 含参处置工单下发)  │
                      └──────────────────┬───────────────────┘
                                         │ (GCC 统一北向标准协议)
┌────────────────────────────────────────▼────────────────────────────────────────┐
│                       GCC 网格管控中心核心平台 (管/监/控/维/审)                    │
│  网格能力矩阵 │ CMDB 模型与发现队列 │ 统一告警与ECC对账 │ 策略自愈与动作引擎 │ 审计链 │
└──────────────────────────┬─────────────────────────────────────┬────────────────┘
                           │ (标准化南向契约)                      │ (标准化南向契约)
        ┌──────────────────▼──────────────────┐   ┌──────────────▼──────────────────┐
        │   模式 A：新建网格（GCC 原生基准套件）  │   │   模式 B：既有网格（轻量 Adapter 层） │
        │  尚未采购外部厂商，直接部署标准开源底座  │   │  存量厂商不改内核，外挂标准适配器     │
        └──────────────────┬──────────────────┘   └──┬──────┬──────┬──────┬─────────┘
                           │                         │      │      │      │
          ┌────────────────┼────────────────┐        ▼      ▼      ▼      ▼
          ▼                ▼                ▼     [ManageOne] [铁信云] [广通优云] [VMware]
     自动发现探针      Prometheus+       Ansible/  OC REST   OpenStack UYUN     vCenter/
    (SNMP/Redfish    Alertmanager       AWX +     +Fault/   +Zabbix/  OpenAPI  Aria Ops
     /Agent)         / Zabbix          NETCONF    Dataset   Prom      +Webhook suite-api
```

---

### 4.2 模式 A：新建网格标准化建设方案（无外部厂商）
针对未采购外部厂商的新建元网格（如原型中预留的“项目三期新建待纳管元网格”），由 GCC 直接配套部署一套**轻量、自主可控的标准开源基线套件**，出厂即 100% 满足 L3 全能力接入：

| 模块 | 推荐标准开源组件组合 | 与 GCC 原生契约衔接方式 |
| :--- | :--- | :--- |
| **资产自动发现** | **LLDPd + SNMPv3 扫描 + Redfish 带外探针 + Node/K8s Exporter** | 发现结果直接投递 `discovery_queue`，自动识别硬件品牌、序列号、拓扑 `connects`/`hosts` 关系 |
| **监控与告警** | **Prometheus + Alertmanager**（云原生/主机/DB）+ **Zabbix**（物理网元/带外） | Alertmanager / Zabbix Webhook 直接按 GCC 标准 JSON 格式推送至 `/api/monitor/alarms/ingest`；PromQL 直连 `/metrics` 查询 |
| **自动化执行** | **Ansible / AWX (REST API)** + **Netmiko/NETCONF Runner** | 原型内置 40+ 原子动作直接通过 AWX Job Template 下发，回传标准步骤日志与退出码 |
| **合规基线检查** | **Ansible 只读核查 Playbook + OpenSCAP/等保脚本** | 定期回传配置实际值，驱动 `config_baselines` 合规比对 |

---

### 4.3 模式 B：四大既有厂商平台具体适配方案

| 厂商平台 | 推荐接入等级 | 资产/CMDB 对接路径 | 监控/告警对接路径 | 自动化动作与编排对接 | 关键避坑点与工程建议 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **华为 ManageOne** | **L1 → L2 → L3** | Adapter 使用 OC 账号调 `/oauth/token`，增量拉取 `/rest/cmdb/v1/instances/{className}` 与 `/rest/tenant-resource/v1/instances/{class-name}`，映射 SYS 与 VDC 关系至 GCC 8 类模型 | **告警优先配 OC“告警订阅(Webhook)”或 Kafka 实时流**（避免轮询限流），兜底用 `/rest/fault/v1/current-alarms`；性能指标按网格定时批量拉取 `/rest/analysis/v1/datasets/{dataSet}` 并缓存 | 虚拟化/云服务层动作调用 **ManageOne AutoOps REST API**；OS/中间件/数据库内部运维动作建议通过 Guest OS 内轻探针或 Ansible 通道执行 | ① **严格区分 OC 运维面与 SC 运营面账号/域名**；② 遵守数据集 API **30次/分钟及对象×指标≤100** 的流控限制，错峰分批采集；③ IaaS 建删改保留在 SC，GCC 仅调运维动作 |
| **铁信云** | **L1 → L2 → L3** | 通过 OpenStack Keystone + Nova/Neutron/Cinder API 同步云主机、宿主机、卷及网络拓扑；物理硬件/交换机经 Zabbix/SNMP 补充 | 直接复用其底层 **Alertmanager Webhook** 与 **Zabbix Webhook Media Type** 向 GCC 推告警；指标通过 PromQL / Zabbix API 拉取 | 对接其现有 **Ansible** 或内置运维脚本通道执行清理、服务启停、巡检等标准化动作 | 重点做好 OpenStack Project/Tenant 到 GCC `gridId` 与 `bizSystem` 的归属映射，解决跨局/多级云池合并视图时的资源重名问题 |
| **广通优云 (UYUN)** | **L1 → L2 → L3** *(最易全量接入)* | 调用优云 CMDB OpenAPI 增量拉取 CI 与拓扑，并利用优云配置变更 Webhook 实时驱动 GCC `discovery_queue` 更新 | 利用优云告警平台降噪收敛后的 **标准 Webhook 出口** 推送至 GCC（可保留优云收敛计数），指标通过优云 Monitor OpenAPI 查询 | 直接将优云操作中心已有作业封装注册为 GCC `ActionItem`（`implType: 'api'`），由 GCC 策略/工单通过 OpenAPI 异步触发并回查步骤日志 | 避免“告警重复降噪”与“策略重复自愈”：若由优云负责底层告警收敛，应在 GCC 标记来源指纹并明确自愈控制权唯一归属 GCC |
| **VMware (vCenter / Aria Ops)** | **L1 → L2** *(虚拟化域)* | 优先对接 **Aria Operations `suite-api`**（支持多 vCenter 与完整资源树）或直连 vCenter REST API (`/rest/vcenter/vm`, `/host`, `/datastore`) | 在 Aria Ops **Outbound Settings** 配置 **Webhook Notification Plugin** + GCC 标准 JSON 模板直推告警；指标通过官方 **Prometheus Pack (`/metrics`)** 或 `suite-api` 拉取 | 虚拟化层动作（快照、安全重启 VM、宿主机维护模式）通过 Aria Orchestrator / vCenter API 封装；**Guest OS 与数据库内部动作由 GCC 带内 Ansible/SSH 补齐** | ① **不要只依赖 vCenter**：纯 vCenter 缺乏性能聚合与出站 Webhook 模板，多集群场景强烈建议以 Aria Ops 作为唯一北向聚合点；② VMware 资源缺少信创、业务负责人等管理属性，须在 GCC `manual` 字段补录 |

---

### 4.4 降低厂商接入成本的 4 项标准化落地策略

1. **适配器解耦原则（Adapter Pattern）**  
   GCC 核心平台永远只认“GCC 标准契约”。所有厂商的私有字段名、认证刷新逻辑（如 ManageOne Token 续期、vCenter Session 保活）、流控退避重试、枚举值转换全部封装在独立的轻量级 **Vendor Adapter** 中，实现核心平台与外部厂商彻底解耦。
2. **下发《标准 Webhook 模板配置包》**  
   针对告警接入，只要产品支持自定义 Webhook（如 Aria Operations、Alertmanager、Zabbix 6+、广通优云、ManageOne 告警订阅），由 GCC 直接提供开箱即用的 JSON Payload 映射模板，实施人员无需编码即可在 1 天内打通告警接入。
3. **实行 L1 → L2 → L3 渐进式准入与三阶段演进**
   * **Stage 1（L1 观测打通，1~2 周）**：完成网格注册、`ci_types` 最小核心字段映射入库、告警 Webhook 实时入 GCC 及 ECC 上报对账；同步确定新建网格的开源基线镜像包。
   * **Stage 2（L2 诊断协同，2~4 周）**：打通 OpenMetrics 指标查询曲线，接入首批只读巡检/基线核查/诊断类 `Action`（如端口光衰检查、磁盘只读分析、主备延迟探活），门户按网格能力自动亮灯开放。
   * **Stage 3（L3 受控闭环，4~6 周）**：开放中/高风险变更动作的 Adapter 对接，强制执行 `paramSchema` 校验、变更时间窗、幂等键、单次执行后置核验及全链路防篡改审计。
4. **交付《GCC 接入契约自检包（Compliance Kit）》**  
   基于当前 GCC 原型中的校验规则（`server/engine/rules.ts`）与 OpenAPI 3.0 Schema，提炼一套离线可运行的契约验证工具与 Mock 接收端：任何新采购或既有厂商在进驻生产元网格前，先针对自检包跑通 CMDB 增量拉取、告警触发/恢复推送、参数校验拒单（11 个原因码）与异步作业回执测试，通过后即可平滑上线。

# 02. GCC 权限模型、统一认证对接与等保国密合规设计

> **对应任务目标**：补全当前原型缺失的**权限页面、后端鉴权与数据模型**；预留**贵司统一认证中心对接接口**（生产主用统一认证、本地认证为辅，测试阶段本地认证为主）；落实**高风险动作双人复核（四眼原则）**以及**国密算法（SM2/SM3/SM4）与等保三级（MLPS 2.0 Level 3）**工程化设计。

---

## 一、权限体系总体模型（四维立体权限架构）

GCC 权限控制由以下四个正交维度共同决定“**谁（Subject）** 在 **哪个网格与业务范围（Scope）** 内，能否通过 **安全前置检查（Guardrail）** 执行 **某项功能或动作（Action）**”：

1. **功能权限（RBAC）**：控制左侧导航域（管/监/控/维/审/权限中心）、页面按钮及后端 REST API 接口访问权限。
2. **数据域权限（5 级网格 + 资源类型 + 业务系统）**：
   - 用户被授予一个或多个网格节点（`region / datacenter / room / zone / meta_grid`），自动向下覆盖所有子孙节点（利用网格路径编码 `path_codes` 前缀匹配高效过滤）；
   - 可选叠加限制操作对象的 `type_code`（如网络运维仅限 `network_switch`、`security`）或 `biz_system`。
3. **动作风险与分类权限（Capability + Risk Level）**：
   - `low`（只读巡检/状态查询）：授权角色直接执行；
   - `medium`（受控启停/日志清理/配置调整）：授权角色在变更窗口内执行，或按策略审批；
   - `high`（主备导接/端口关闭/全网策略修改/急停开关/解锁 `manual_locked`/凭据修改）：**强制触发“双人复核审批（四眼原则）”**。
4. **机器/服务身份权限（Service Account）**：
   - 专门隔离 **ECC 北向网关**、**厂商 Adapter**、**监控 Webhook 推送源** 的接口访问范围，防止外部推送源越权调用执行接口。

---

## 二、权限与安全核心数据模型（PostgreSQL DDL 设计）

> 本节表结构作为原型 `server/db.ts` 的增量核心表，完整 DDL 汇总于 `docs/04-GCC数据库DDL与OpenAPI核心接口规范.md`。

### 2.1 核心表清单与职责

| 表名 | 核心职责 | 关键字段设计 |
| :--- | :--- | :--- |
| **`sys_users`** | 用户主表 | `user_id`, `username`(唯一), `real_name`, `emp_no`, `dept_name`, `auth_source`(`sso`\|`local`), `external_subject`(统一认证唯一标识), `password_hash`(SM3盐值哈希), `mfa_secret_enc`(SM4加密), `status`(`active`\|`locked`\|`disabled`), `pwd_updated_at`, `failed_login_count`, `locked_until` |
| **`sys_roles`** | 角色定义表 | `role_id`, `role_code`(`admin`,`lead`,`duty_ops`,`net_ops`,`host_ops`,`dba`,`auditor`,`grid_admin`), `role_name`, `max_risk_level`(`low`\|`medium`\|`high`), `allowed_app_categories_json`, `is_builtin`, `status` |
| **`sys_user_roles`** | 用户-角色关联 | `id`, `user_id`, `role_id`, `expires_at`(支持值班临时授权自动失效) |
| **`sys_permissions`** | 权限点字典 | `perm_id`, `perm_code`(如 `manage:cmdb:edit`, `control:killswitch:toggle`), `perm_type`(`menu`\|`button`\|`api`), `domain`, `api_pattern`, `http_method` |
| **`sys_role_permissions`** | 角色-权限点映射 | `role_id`, `perm_id` |
| **`sys_user_grid_scopes`** | 网格与业务数据域授权 | `scope_id`, `user_id`, `grid_id`, `grid_path_prefix`(加速前缀查询), `allowed_type_codes_json`, `allowed_biz_systems_json`, `access_mode`(`read`\|`operate`\|`admin`) |
| **`sys_approval_policies`** | 高风险四眼审批策略 | `approval_policy_id`, `trigger_type`(`risk_high`\|`action_id`\|`kill_switch`\|`ci_unlock`\|`policy_enable`), `target_ref`, `require_distinct_approver`(固定 `true`), `approver_roles_json`, `expire_minutes` |
| **`sys_approval_requests`** | 四眼审批单据表 | `request_id`, `approval_policy_id`, `applicant_id`, `applicant_name`, `action_code`, `target_summary`, `payload_json`, `payload_sm3_digest`, `status`(`pending`\|`approved`\|`rejected`\|`expired`\|`executed`), `approver_id`, `approver_name`, `approve_comment`, `approved_at`, `expires_at` |
| **`sys_credentials`** | 带内/带外凭据托管库 | `cred_id`, `cred_name`, `cred_type`(`ssh_key`\|`ssh_pwd`\|`snmpv3`\|`ipmi_bmc`\|`redfish`\|`openapi`), `grid_id`, `username`, `secret_ciphertext`(SM4-GCM加密), `extra_meta_json`, `key_version`, `last_rotated_at` |
| **`sys_service_accounts`** | 南北向服务凭证表 | `svc_id`, `svc_name`, `svc_type`(`ecc_gateway`\|`vendor_adapter`\|`webhook_source`), `app_key`, `app_secret_hash`(SM3), `sm2_public_key`, `allowed_grid_ids_json`, `allowed_scopes_json`, `ip_whitelist_json`, `status` |

### 2.2 角色默认权限矩阵（对齐并扩展原型 6 角色 + 新增审计员）

| 角色编码 | 中文名称 | 管(CMDB/模型) | 监(告警/阈值/ECC) | 控(策略/急停/工单) | 维(门户/编排/动作) | 审(审计日志) | 系统与权限中心 | 网格管理员范围 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `admin` | 平台超级管理员 | 全量读写（禁改`auto`非空值） | 全量读写 | 策略创建/启停/急停 | 全量使用+动作注册 | **只读**（不可删改） | **用户/角色/网格/凭据管理** | 全局或授权根 |
| `auditor` *(新增)* | **安全审计员（三权分立）** | 只读 | 只读 | 只读（不可执行） | 只读 | **审计链校验+导出** | **仅看权限变更审计** | 全局只读 |
| `lead` | 班组长 / 运维主管 | 读写台账/入库审核 | 告警处置/ECC补报 | **双人复核审批人** / 急停 | 全量执行+流程发布 | 只读本网格 | 查看本网格授权 | 授权属地/DC |
| `duty_ops` | 7×24 值班运维 | 只读+补录台账 | **告警认领/关闭/触发自愈** | 人工待办/提交审批 | 低/中风险卡片执行 | 只读本网格 | 个人中心 | 授权网格 |
| `net_ops` | 网络运维工程师 | 读写网络设备CI | 网络告警处置 | 提交通用/网络高危申请 | 网络/监控/自动化分类 | 只读本网格 | 个人中心 | 授权网格+`network_switch` |
| `host_ops` | 主机运维工程师 | 读写物理机/VM/K8s | 主机告警处置 | 提交主机高危变更申请 | 服务器/容器/存储分类 | 只读本网格 | 个人中心 | 授权网格+主机/容器 |
| `dba` | 数据库运维工程师 | 读写数据库CI | 数据库告警处置 | 提交主备切换审批申请 | 数据库/存储/自动化分类 | 只读本网格 | 个人中心 | 授权网格+`db_instance` |

> **等保三级“三权分立”约束**：`admin`（系统管理员）可配置用户和角色，但**严禁删除或篡改 `audit_logs`**；`auditor`（安全审计员）可审计管理员操作并校验哈希链完整性，但**不能执行任何运维变更或修改权限**。

---

## 三、统一认证中心预留接口（SPI）与双模认证切换

为满足“**生产以贵司现有统一认证中心为主、本地认证为辅；开发测试期先以本地认证为主；当前未提供对接文档，先预留标准接口**”的要求，在 Spring Boot `gcc-iam` 模块中设计**认证提供者 SPI（Service Provider Interface）**。

### 3.1 Java SPI 接口定义设计

```java
// 1. 认证模式枚举（配置文件切换：local | sso_primary | dual）
public enum AuthMode {
    LOCAL_ONLY,      // 本地开发测试默认模式：仅本地账密 + 本地MFA
    SSO_PRIMARY,     // 生产标准模式：主走统一认证中心，本地仅保留应急管理员 break-glass 登录
    DUAL_HYBRID      // 过渡期双模：前台默认跳转统一认证，支持切换本地账号登录
}

// 2. 统一认证中心 SPI 契约（后续拿到贵司对接文档后，只需新增一个实现类，零改动业务与权限逻辑）
public interface IdentityProviderSpi {

    /** 提供方标识，如 "corp_sso_oidc", "corp_sso_cas", "corp_sso_ticket", "local_db" */
    String providerCode();

    /** 生成跳转至统一认证中心登录页的 URL（包含防 CSRF state 与回调地址） */
    SsoAuthorizeRedirect buildAuthorizeUrl(String state, String clientRedirectUri);

    /** 用统一认证中心回调的 code / ticket / token 换取标准化身份信息 */
    ExternalUserIdentity exchangeAndVerify(SsoCallbackPayload payload);

    /** 校验统一认证中心颁发的会话/令牌是否依然有效（单点登出或定期刷新） */
    boolean introspectSession(String externalSessionId);

    /** 生成单点登出（SLO）跳转地址 */
    String buildLogoutUrl(String externalSessionId, String postLogoutUri);
}
```

### 3.2 统一身份标准化映射模型（`ExternalUserIdentity`）
无论贵司统一认证中心采用 **OIDC/OAuth2、CAS 2.0/3.0、SAML 2.0、还是私有网关 Header / Ticket 接口**，适配器实现类只需将返回结果映射为以下标准结构：
- `externalSubject`（统一认证全局唯一用户 ID / 工号）
- `username`（登录名）
- `realName`（中文姓名）
- `deptCode` / `deptName`（部门编码与名称）
- `externalRoleCodes`（统一认证透传的岗位/角色标签，支持通过映射表自动关联 GCC 本地角色，也可在 GCC 内二次细粒度授权）
- `email` / `mobileMasked`

### 3.3 双模登录流程与应急兜底（Break-Glass）
1. **本地开发/测试期（`gcc.auth.mode=LOCAL_ONLY`）**：
   - 前端登录页直接展示账号密码 + 图形验证码表单，调用 `POST /api/iam/auth/local-login`；
   - 支持内置演示测试账号一键/快捷切换提示（仅在 `spring.profiles.active=dev` 时开放，生产编译/配置强制关闭）。
2. **生产运行期（`gcc.auth.mode=SSO_PRIMARY`）**：
   - 未登录访问受保护页面时，前端调用 `GET /api/iam/auth/config` 获取认证入口并自动重定向至统一认证中心；
   - 统一认证回调 `POST /api/iam/auth/sso/callback` → 校验成功后查找或自动同步（JIT Provisioning）`sys_users` 记录 → **仍由 GCC 本地的 `sys_user_roles` 与 `sys_user_grid_scopes` 生成最终业务权限上下文**，签发 GCC 内部短期 AccessToken + Redis 会话；
   - **本地认证应急入口（`/login?mode=emergency`）**：仅当统一认证中心故障不可用且满足白名单 IP + 应急开关激活时，允许预设的应急管理员使用本地账号 + MFA 登录并触发高危安全审计告警。

---

## 四、高风险动作“双人复核审批（四眼原则）”机制

针对“高风险动作强制双人复核”，系统在**执行引擎前置拦截**，不允许绕过：

### 4.1 强制触发四眼原则的场景清单
1. 执行 `riskLevel = 'high'` 的任意原子动作或一键运维卡片（如 `ACT-DB-FAILOVER` 主备切换、`ACT-NET-PORT-CFG` 生产端口关闭、`ACT-K8S-EVICT` 节点驱逐等）；
2. 触发或解除 **全局执行急停开关（Kill Switch）**；
3. 解锁处于 `manual_locked` 状态的资源设备；
4. 新增或变更 `enabled` 状态的自动化自愈/导接策略；
5. 新增、查看/轮换或删除 `sys_credentials` 设备执行凭据。

### 4.2 状态流转与防绕过校验规则
```text
发起人 (A) 提交高风险操作
   │
   ▼  后端计算操作载荷的 SM3 摘要 (payload_sm3_digest) 并写入 sys_approval_requests (status=pending)
   │  同时在对应网格生成 manual_tasks (source_type='approval_request')
   │
复核人 (B) 在「审批中心 / 人工待办」查看待批详情（含目标CI、动作版本、完整参数、影响面拓扑）
   │
   ├─► 校验 1：approver_id !== applicant_id （强制拒绝本人审批本人！）
   ├─► 校验 2：复核人具备该网格操作权且角色在 approver_roles_json 内
   ├─► 校验 3：二次核验当前 payload_sm3_digest 未被篡改且未超过有效期 (expires_at)
   │
   ▼  复核人 (B) 确认密码/MFA二次验证后点击「批准并执行」
   │
   ▼  系统自动触发执行作业 (operator 记录为 "发起人A / 复核人B")，写入双人签名审计链
```

---

## 五、国密（SM2/SM3/SM4）与等保三级（MLPS 2.0）合规落地设计

### 5.1 国密算法应用场景矩阵

| 算法 | 用途定位 | 具体落地位置 |
| :--- | :--- | :--- |
| **SM2**（非对称加密/签名） | 身份签名与传输加密 | ① 国密 HTTPS/TLCP（网关双证书配置）；② 登录密码/前端敏感表单传输加密；③ ECC 北向工单与 Adapter 回执报文数字签名验签；④ 高风险审批复核电子签章 |
| **SM3**（密码杂凑） | 不可逆摘要与防篡改 | ① 本地用户密码加随机盐 `SM3(salt + pwd)` 存储；② **审计日志防篡改链式哈希 `hash = SM3(prevHash + payload)`**（替换原型的 SHA-256）；③ 文件/脚本/配置基线快照完整性校验 |
| **SM4**（对称分组加密，GCM/CBC） | 敏感数据落盘加密 | ① `sys_credentials` 中所有 SSH 密码/私钥、SNMPv3 口令、IPMI/BMC 密码、厂商 API Secret 的落盘加密（信封加密：主密钥 KEK 放 KMS/环境变量，每条记录独立 DEK）；② `sys_users` 手机号/MFA 密钥加密存储；③ 数据库导出/备份文件加密 |

### 5.2 等保三级核心技术要求对照落地

| 等保三级控制点 | GCC 具体实现方案 |
| :--- | :--- |
| **身份鉴别与防暴力破解** | 密码复杂度（≥10位含大小写数字特殊字符）、90 天过期提醒、连续登录失败 5 次锁定 15 分钟、本地登录强制图形验证码 + 可选 TOTP MFA；会话空闲 15 分钟自动超时 |
| **访问控制与三权分立** | 默认拒绝（Deny by Default）；严格分离 **系统管理员(`admin`)、安全审计员(`auditor`)、业务运维(`ops`/`lead`)**；后端所有接口通过 AOP 注解 `@RequirePerm` + `@GridScopeCheck` 强制拦截，不信任前端传入的 `role`/`operator` |
| **安全审计与防篡改** | 覆盖全部登录登出、权限变更、网格变更、CMDB 改写、作业下发、审批复核；审计日志 `audit_logs` 在 DB 层禁止 `UPDATE/DELETE`，每日自动生成 SM3 链校验报告并支持导出至外部 SIEM（Syslog RFC 5424） |
| **通信保密与数据完整性** | 生产网关强制 TLS 1.2/1.3 或国密 TLCP（`ECDHE-SM4-GCM-SM3`）；数据库内网连接启用 SSL；禁止日志、报错栈、API 响应中打印明文凭据 |
| **剩余信息与备份恢复** | 敏感内存字节数组用完即清零；PostgreSQL 每日全量加密备份 + WAL 归档；保留至少 **180 天**在线审计与操作日志 |

---

## 六、前端（Vue 3）需补全的权限相关页面清单

在原型现有 `overview / workbench / screen / manage / monitor / control / studio / audit` 之外，新增以下 Vue 路由与页面组件：

1. **`/login`（登录与双模认证入口页）**：
   - 支持根据 `/api/iam/auth/config` 自动显示「企业统一认证登录（主按钮）」与「本地账号密码登录（开发测试模式展开 / 生产环境收起或受控应急入口）」。
2. **`/profile`（个人中心与我的权限视图）**：
   - 展示当前登录人基本信息、认证来源（统一认证 / 本地）、已授权角色、**可视化网格权限范围树**、可执行最高风险等级、最近操作与我发起的审批单。
3. **`/system/users`（用户与组织管理）**：
   - 用户列表、同步统一认证账号/新增本地测试账号、启用/禁用/解锁、分配角色、**配置用户多级网格数据授权范围**。
4. **`/system/roles`（角色与功能权限矩阵）**：
   - 树形配置“业务域/菜单 → 按钮/接口 → 运维卡片分类 → 最大可执行风险等级”。
5. **`/system/approvals`（四眼审批策略与复核中心）**：
   - 配置哪些高风险操作需双人复核；提供独立的待我复核队列（可联动「控 → 人工待办」），支持查看载荷 diff、执行前拓扑影响面及复核确认密码弹窗。
6. **`/system/credentials`（设备凭据库与南北向服务接入凭证）**：
   - 托管 `SSH/SNMPv3/IPMI/Redfish/厂商OpenAPI` 凭据（密文 SM4 存储，前端仅显示掩码与关联网格）；管理 ECC 网关与厂商 Adapter 的 `AppKey/SM2公钥/IP白名单`。
7. **`/system/security-audit`（安全合规与权限审计视图）**：
   - 专供安全审计员查看登录异常、越权拦截、凭据调用、角色权限变更记录，并提供**“一键校验 SM3 审计链完整性”**按钮。

> **原型顶部切换器改造**：移除 `src/App.tsx` 顶栏的 `切换演示角色` 下拉框；若需在开发期快速切换测试账号，仅在 `VITE_ENABLE_DEV_IMPERSONATE=true`（非生产环境）时于登录页提供测试账号快捷填充，严禁在后端放行未签名角色切换。

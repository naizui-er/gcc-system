# GCC 生产工程开发规范（AI 编码必读约束）

## 1. 技术栈强制约定
- 前端：Vue 3.5+ (`<script setup lang="ts">`) + TypeScript + Vite + Pinia + Vue Router 4 + Element Plus + Tailwind CSS v4 + ECharts + @vue-flow/core。禁止引入 React。
- 后端控制面：Java 17 LTS + Spring Boot 3.3 + Spring Security 6 + MyBatis-Plus + PostgreSQL 16 + Redisson + Spring Kafka + Flyway + BouncyCastle (SM2/SM3/SM4)。
- 南向执行与适配器：Python 3.11+ + FastAPI + Pydantic v2 + ansible-runner + netmiko + ncclient。

## 2. 不可违背的业务红线（Invariants）
1. **严禁资源供给**：GCC 绝对禁止受理 `vm_create`、`vm_clone`、`vm_delete`、`quota_change`、`service_catalog`、`billing` 指令，命中返回 `ERR_TYPE_NOT_ALLOWED`。
2. **单次自愈不重试**：策略自愈仅执行 1 次，静默等待后核验指标仍未达标时，立即将 CI 置为 `manual_locked` 并生成 `manual_tasks`，严禁循环自动重试。
3. **CMDB 读写权分离**：`collectMode = 'auto'` 且已有非空值的属性，禁止前端/人工 API 修改；发现队列新设备必须进入 `discovery_queue`，禁止静默直接写入 `cis`。
4. **四眼原则不可绕过**：高风险动作（`risk_level = 'high'`）、全局急停、人工解锁、凭据变更必须经由 `sys_approval_requests` 双人复核（强制校验 `approver_id != applicant_id`）。
5. **网格数据隔离**：所有查询和写入接口必须在服务端结合当前用户的 `sys_user_grid_scopes` 做强校验，严禁信任前端传入的 `role`、`operator` 或越权 `gridId`。
6. **严禁硬编码默认网格**：禁止在业务代码中出现 `'GRD-META-SH-CORE-A1'` 等演示默认 ID。

## 3. 安全与编码底线
- 严禁字符串拼接 SQL（MyBatis-Plus 使用 `#{} `参数绑定）和拼接 Shell 命令（Python 必须以 JSON `extravars` 调用 `ansible-runner`）。
- 所有敏感凭据落库前使用 SM4-GCM 加密，密码与审计链使用 SM3，API 响应与日志中脱敏处理。
- 每一个后端 Service/Rule 类必须同步编写 JUnit 5 单元测试，覆盖所有拒绝原因码与越权分支。

## 4.工作目录约定
- 所有的代码文件统一写入`gcc-server`和`gcc-ui`,其中`gcc-server`为服务端代码根目录，`gcc-ui`为前端UI代码根目录，如果存在需要部署的python独立工作引擎，可以新增一个`gcc-engine`文件夹作为其根目录
- 公司域名为：`crc.cr`
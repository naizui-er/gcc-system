# 08. 内网 DevX 大模型路由与离线 MCP / Skill / 插件配置指南

> **适用环境**：纯内网离线研发环境，依托**阿里云 DevX 应用**（内置 `deepseek-V4.1`、`qwen3.8`、`deepseek-v4-flash`、`Qwen3.8-Flash-Next-FP8`）及本地 IDE（VS Code / IntelliJ IDEA），推进 **Vue 3 + Java 17 Spring Boot 3 + Python 3.11 执行引擎 + PostgreSQL 16** 完整 GCC 系统开发。

---

## 一、DevX 平台 4 款可选模型分工与参数配置推荐

建议采用 **“双旗舰模型主攻设计与核心编码 + Flash/FP8 模型承担补全与单测”** 的混合路由策略，兼顾复杂业务逻辑准确率与高频编码响应速度：

| DevX 可选模型 | 推荐角色定位 | 精准适配的 GCC 研发场景 | 推荐推理参数与提示 |
| :--- | :--- | :--- | :--- |
| **`deepseek-V4.1`** | **核心引擎与安全审查主力** | ① **Java 17 复杂状态机与高并发**：`gcc-iam` 四眼原则审批、Redisson CI 分布式互斥锁、Kahn DAG 编排调度器、单次自愈不重试闭环、ECC 11 个拒绝原因码两级校验<br>② **复杂 SQL 编写**：PostgreSQL 16 递归 CTE 拓扑影响分析、分区 DDL、JSONB GIN 索引查询<br>③ **安全越权与注入审计**：审查越权 `gridId`、MyBatis `${}`、Python 命令注入漏洞 | `temperature: 0.1`<br>`top_p: 0.9`<br>用于 Agent/Architect/Review 模式 |
| **`qwen3.8`** | **中文长文档对齐 & Vue 3 全栈主力** | ① 精准解析 `docs/01~07` 大篇幅中文接口契约与四大厂商（ManageOne/铁信云/优云/VMware）字段映射<br>② **Vue 3 + TypeScript + Element Plus + Tailwind CSS v4 + `@vue-flow/core` + ECharts 前端迁移**（对照原型 `src/components/**`）<br>③ Python FastAPI Adapter 与 OpenAPI 3.0 YAML 接口生成<br>④ 与 `deepseek-V4.1` 互做交叉 Code Review | `temperature: 0.1 ~ 0.2`<br>长上下文文档对齐优选 |
| **`Qwen3.8-Flash-Next-FP8`** | **超低延迟行内补全（FIM）** | ① IDE **Tab 行内代码自动补全**（低延迟、高吞吐）<br>② 批量样板代码生成：MyBatis-Plus Entity/Mapper/DTO、Pinia Store、Element Plus 表单校验规则<br>③ 中间件配置模板调整（`postgresql.conf`、`nginx.conf`、`alertmanager.yml`、`ansible.cfg`） | `temperature: 0.0`<br>专用于 Inline FIM 补全 |
| **`deepseek-v4-flash`** | **快速单测生成与日志排错** | ① 批量生成 **JUnit 5 / Pytest / Vitest** 单元测试与边界 Mock 数据<br>② 快速定位 Maven 编译错误、Spring Boot 启动报错、Vite 构建依赖与 Docker Compose 异常日志<br>③ 生成 Ansible Playbook 骨架与 Git Commit Summary | `temperature: 0.2` |

### DevX 上下文与防幻觉操作准则
1. **固化规则**：将 `docs/05-大模型辅助开发指南与提示词工程库.md` 中的 `AGENTS.md` 写入代码仓库根目录，并在 DevX 中设为默认加载规则。
2. **上下文定量投喂**：每次会话仅附带 **`AGENTS.md` + 1 份对应设计文档 + 对应原型参照文件**（如开发控域时只附 `docs/03`、`docs/04` 片段与原型 `server/engine/rules.ts`），切勿一次把 15 个文档全塞进会话。
3. **双旗舰交叉审查**：所有涉及 **认证鉴权、四眼审批、国密 SM2/3/4 加解密、Ansible 执行参数** 的代码，用 `deepseek-V4.1` 生成后，切换 `qwen3.8` 按 `docs/05` 第四节审查清单复核一遍。

---

## 二、开源 MCP Server 推荐（100% 适配纯内网离线）

> **重要避坑**：像 `Context7` 这类需要联网检索最新官方文档的 MCP **在纯内网不可用**；应全部选用**直连本地数据库/代码库/OpenAPI 契约/本地浏览器**的开源 MCP，并用本地 `docs/references/` 静态速查文档替代联网检索。

| MCP 名称 | 开源项目/包名 | 在 GCC 开发中的核心价值 |
| :--- | :--- | :--- |
| **PostgreSQL / DBHub MCP** | `@bytebase/dbhub` 或 `@modelcontextprotocol/server-postgres` | 直连测试机 Node 1 的 PostgreSQL 16（配**只读账号**），让 DevX 模型直接读取表结构、JSONB 字段与 `EXPLAIN ANALYZE` 计划，杜绝字段幻觉与全表扫描 |
| **Filesystem MCP** | `@modelcontextprotocol/server-filesystem` | 受控挂载项目源码、`docs/` 与静态技术参考目录（若 DevX 通过外部 MCP 接入） |
| **Git MCP** | `mcp-server-git`（Python） | 读取本地 `git diff` 与提交历史，辅助增量 Code Review 与变更影响总结 |
| **OpenAPI Schema MCP** | `mcp-openapi-schema` | 挂载后端导出的 `openapi.json`，在 Vue 3 前端与 Python Adapter 开发时精确检索接口路径与字段定义 |
| **Playwright MCP** | `@playwright/mcp` | 内网预装离线 Chromium 后，驱动浏览器自动访问测试前端，走通登录、四眼审批、CMDB 入库、拓扑与告警闭环回归测试 |

---

## 三、开源 Agent Skills 推荐与 GCC 专属 Skill 模板

推荐在项目仓库 `.agent/skills/`（或 DevX 平台配置的 Skills 目录）中沉淀纯 Markdown 规范文件，零联网依赖即可跨团队共享：

### 3.1 推荐引入的开源社区 Skills
1. **`obra/superpowers`（精选工程流程 Skill）**：引入其中的 `test-driven-development`（先写失败测试再实现）、`systematic-debugging`（根因定位）、`verification-before-completion`（交付前实测验证），抑制 AI 跳过测试直接改代码。
2. **`vuejs-ai/skills` / `antfu/skills`（前端规范 Skill）**：引入 Vue 3 `<script setup>`、Pinia、Vite 与 TypeScript 严格模式规范。

### 3.2 建议直接创建的 3 个 GCC 专属本地 Skill

#### 1. `.agent/skills/gcc-invariants-guard/SKILL.md`
```markdown
---
name: gcc-invariants-guard
description: 在修改或生成 GCC 后端规则、API、前端交互时强制校验 6 条不可违背的业务红线与 11 个标准原因码。
---
# GCC 核心不变量守卫
1. 严禁受理资源供给指令（vm_create/vm_clone/vm_delete/quota_change/service_catalog/billing），必须拒绝并返回 `ERR_TYPE_NOT_ALLOWED`。
2. 策略自愈仅执行 1 次，静默等待后复查仍超阈值必须立即置 CI 为 `manual_locked` 并转 `manual_tasks`，严禁循环自动重试。
3. CMDB `collectMode = 'auto'` 且已有非空值的字段禁止人工覆盖；发现设备必须先入 `discovery_queue`，严禁静默写入 `cis`。
4. 高风险动作（`risk_level = 'high'`）、全局急停、人工解锁、凭据变更必须走 `sys_approval_requests` 四眼审批，强制校验 `approver_id != applicant_id`。
5. 所有接口强制按当前登录人 `sys_user_grid_scopes` 过滤数据范围，严禁信任前端传递的 `role`、`operator` 或越权 `gridId`。
6. 严禁在生产代码中硬编码 `'GRD-META-SH-CORE-A1'` 等演示默认网格 ID。
```

#### 2. `.agent/skills/gcc-java17-security/SKILL.md`
```markdown
---
name: gcc-java17-security
description: 约束 Java 17 + Spring Boot 3 + Spring Security 6 + 国密 SM2/SM3/SM4 及等保三级编码规范。
---
# Java 17 安全与并发规范
1. JDK 基准为 Java 17 LTS，不使用 Java 21 虚拟线程 API；外部 HTTP（Adapter/ECC/时序库）统一使用隔离的 `ThreadPoolTaskExecutor` + HttpClient 5 连接池 / `WebClient`。
2. 严禁 MyBatis `${}` 字符串拼接，必须使用 `#{}` 参数绑定。
3. 登录密码与审计链哈希使用国密 SM3；敏感凭据（`sys_credentials`）落盘必须使用 SM4-GCM；ECC 与 Adapter 报文校验使用 SM2 验签。
4. 对涉及 CI 变更的接口必须先获取 Redisson 分布式锁 `gcc:lock:ci:{ciId}`，拿不到锁立即返回 `ERR_BUSY`。
```

#### 3. `.agent/skills/gcc-ansible-safe/SKILL.md`
```markdown
---
name: gcc-ansible-safe
description: 约束 Python 3.11 + ansible-runner + netmiko/ncclient 执行引擎的防注入与并发安全规范。
---
# Python 自动化安全执行规范
1. 严禁使用 `subprocess(..., shell=True)` 或将用户输入字符串拼接进 shell/Playbook 命令。
2. 所有参数必须经 `ParamFieldSchema` 正则校验后，作为 JSON `extravars` 传入 `ansible_runner.run()`，Playbook 内引用变量必须加 `| quote`。
3. 私钥与凭据仅在内存/临时隔离目录使用并在 `finally` 中立即擦除，日志与步骤 stdout 严禁打印明文口令。
```

---

## 四、开源 IDE 插件推荐（支持全离线安装）

| 适用环境 | 插件名称 | 作用与等保/工程价值 |
| :--- | :--- | :--- |
| **AI 编码连接器（可选）** | **`Continue`** / **`Cline`**（开源） | 若除 DevX Web 端外需在本地 VS Code / IDEA 对接内网 DevX 模型网关，可直接配置内网 API BaseURL，分别绑定 `Qwen3.8-Flash-Next-FP8`（补全）和 `deepseek-V4.1`（对话/MCP） |
| **安全静态扫描（必装）** | **`SonarLint`**（VS Code / IDEA 开源离线） | **强烈推荐**：完全离线运行，写代码时实时拦截 SQL 注入、硬编码密钥、资源泄漏与并发隐患，直接辅助过等保三级代码审计 |
| **Java 17（VS Code）** | `Extension Pack for Java`（Red Hat）、`MyBatisX` | 完整 Maven 构建、JUnit 5 调试与 MyBatis Mapper/XML 互跳 |
| **Java 17（IDEA）** | `MyBatisX`、`Alibaba Java Coding Guidelines` | 代码规约实时提示与 Mapper 跳转 |
| **Vue 3 前端** | `Vue - Official (Volar)`、`Tailwind CSS IntelliSense`、`ESLint` | Vue 3 `<script setup>` + TS 类型检查与样式提示 |
| **Python 与运维配置** | `Python`、`Ruff`、`Red Hat YAML`、`Ansible`、`PostgreSQL`（或 DBeaver 社区离线版） | 校验 `docker-compose.yml`、Playbook、Alertmanager YAML 及直连调试 PG 16 |

---

## 五、纯内网离线下载与部署全流程

请在**可联网准备机（与内网同为 x86_64 架构）**上执行以下打包步骤，拷入内网开发机或测试服务器后按顺序安装。

### 5.1 离线下载打包步骤（联网机执行）

#### 1. IDE 插件离线包下载
- **VS Code / Open VSX 插件**：建议从开源插件站 `https://open-vsx.org/` 搜索并下载 `.vsix` 离线包（如 `continue.continue`、`saoudrizwan.claude-dev` (Cline)、`SonarSource.sonarlint-vscode`、`Vue.volar`、`redhat.java`、`vscjava.vscode-maven`、`redhat.ansible`、`redhat.vscode-yaml`）；或直接在联网机装好插件后打包 `~/.vscode/extensions` 目录。
- **IDEA 插件**：从 `https://plugins.jetbrains.com/` 按本地 IDEA 版本号下载对应 `.zip` 离线包。

#### 2. Node.js 类 MCP Server 离线打包（禁止内网用 `npx`）
```bash
mkdir -p /opt/gcc-mcp && cd /opt/gcc-mcp
npm init -y
npm install \
  @bytebase/dbhub \
  @modelcontextprotocol/server-postgres \
  @modelcontextprotocol/server-filesystem \
  @playwright/mcp \
  mcp-openapi-schema

# 若启用 Playwright MCP，必须同步下载离线 Chromium 浏览器内核
npx playwright install chromium
tar -czf gcc-mcp-node-bundle.tar.gz /opt/gcc-mcp ~/.cache/ms-playwright
```

#### 3. Python 类 MCP Server 离线打包
```bash
mkdir -p /opt/gcc-mcp-py/wheelhouse
pip download -d /opt/gcc-mcp-py/wheelhouse mcp-server-git
tar -czf gcc-mcp-py-bundle.tar.gz /opt/gcc-mcp-py
```

#### 4. 开源 Skills 仓库打包
```bash
mkdir -p /opt/gcc-skills && cd /opt/gcc-skills
git clone --depth 1 https://github.com/obra/superpowers.git
git clone --depth 1 https://github.com/vuejs-ai/skills.git
tar -czf gcc-skills-bundle.tar.gz /opt/gcc-skills
```

### 5.2 内网导入与配置步骤（内网开发机执行）

1. **安装离线 IDE 插件**：
   ```bash
   # VS Code 批量离线安装 .vsix
   for f in ./vsix-packages/*.vsix; do code --install-extension "$f"; done
   # IDEA：Settings -> Plugins -> 齿轮图标 -> Install Plugin from Disk... 选择 .zip
   ```
2. **解压并配置本地离线 MCP（关键：用 `node` 启动，绝不用 `npx`）**：
   ```bash
   tar -xzf gcc-mcp-node-bundle.tar.gz -C /
   tar -xzf gcc-mcp-py-bundle.tar.gz -C /
   python3 -m venv /opt/gcc-mcp-py/venv
   /opt/gcc-mcp-py/venv/bin/pip install --no-index --find-links=/opt/gcc-mcp-py/wheelhouse mcp-server-git
   ```
   在内网 DevX / Cline 的 MCP 配置文件（`mcp_settings.json`）中填入：
   ```json
   {
     "mcpServers": {
       "gcc-pg-readonly": {
         "command": "node",
         "args": [
           "/opt/gcc-mcp/node_modules/@bytebase/dbhub/dist/index.js",
           "--dsn", "postgres://gcc_readonly:${PG_RO_PASS}@10.20.10.11:5432/gcc_prod"
         ]
       },
       "gcc-git": {
         "command": "/opt/gcc-mcp-py/venv/bin/mcp-server-git",
         "args": ["--repository", "/path/to/gcc-project"]
       },
       "gcc-playwright": {
         "command": "node",
         "args": [
           "/opt/gcc-mcp/node_modules/@playwright/mcp/cli.js",
           "--headless"
         ]
       }
     }
   }
   ```
3. **Continue 多模型对接内网 DevX 示例（`~/.continue/config.yaml`，可选）**：
   ```yaml
   name: GCC-Intranet-DevX
   version: 1.0.0
   models:
     - name: DeepSeek-V4.1 (架构/后端主力)
       provider: openai
       model: deepseek-V4.1
       apiBase: http://<内网DevX网关地址>/v1
       apiKey: ${DEVX_API_KEY}
       roles: [chat, edit, apply]
     - name: Qwen3.8 (前端/中文契约主力)
       provider: openai
       model: qwen3.8
       apiBase: http://<内网DevX网关地址>/v1
       apiKey: ${DEVX_API_KEY}
       roles: [chat, edit]
     - name: Qwen3.8-Flash-Next-FP8 (行内补全)
       provider: openai
       model: Qwen3.8-Flash-Next-FP8
       apiBase: http://<内网DevX网关地址>/v1
       apiKey: ${DEVX_API_KEY}
       roles: [autocomplete]
     - name: DeepSeek-V4-Flash (快速单测/排错)
       provider: openai
       model: deepseek-v4-flash
       apiBase: http://<内网DevX网关地址>/v1
       apiKey: ${DEVX_API_KEY}
       roles: [chat]
   ```
4. **导入 Skills 至代码仓**：将解压并裁剪后的 `superpowers`、`vuejs-ai` 技能文件夹连同第 3.2 节的 3 个 GCC 专属 Skill 放入新工程 `.agent/skills/` 目录并提交到内网 Git 仓库，确保全团队研发一致生效。

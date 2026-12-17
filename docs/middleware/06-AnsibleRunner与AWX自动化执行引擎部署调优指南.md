# MW-06. Ansible Runner 与 AWX 自动化执行引擎部署调优指南

> **组件定位**：GCC 控域/维域的带内与网络执行核心引擎。测试及轻量化场景推荐 **Python FastAPI + `ansible-runner` + `netmiko/ncclient`**（内存 < 300MB、响应毫秒级）；万台规模多团队生产可选配 **AWX (Ansible Automation Platform 上游)** 或多节点 `ansible-runner` Worker 池水平扩容。  
> **信创适配**：纯 Python + 标准 OpenSSH / NETCONF 协议，天然支持银河麒麟、openEuler、海光/鲲鹏宿主机。

---

## 一、离线获取与部署方案

### 1.1 离线 Python 执行器镜像构建（联网机打包）
在联网构建机上编写 `Dockerfile.runner` 并打包离线镜像（也可下载 PyPI `wheelhouse` 离线安装）：
```dockerfile
FROM python:3.11-slim-bookworm
WORKDIR /opt/gcc-runner
# 离线 wheel 安装 ansible-core, ansible-runner, fastapi, uvicorn, netmiko, ncclient, redis, httpx
COPY wheelhouse /wheelhouse
COPY requirements.txt .
RUN pip install --no-index --find-links=/wheelhouse -r requirements.txt
# 安装 sshpass / openssh-client（若离线需提前在基础镜像或离线 deb 中包含）
COPY app /opt/gcc-runner/app
COPY playbooks /opt/gcc-runner/playbooks
COPY ansible.cfg /etc/ansible/ansible.cfg
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8500", "--workers", "4"]
```
导出离线包：
```bash
pip download -d wheelhouse ansible-core==2.16.6 ansible-runner==2.4.0 fastapi uvicorn[standard] netmiko ncclient redis httpx confluent-kafka
docker build -t gcc-ansible-runner:1.0 -f Dockerfile.runner .
docker save -o gcc-ansible-runner.tar gcc-ansible-runner:1.0
```

### 1.2 生产可选 AWX 离线部署要点
若企业要求可视化独立任务审计与 RBAC 隔离界面，可在 K8s (`k3s`) 上通过 `awx-operator` 离线镜像包部署 AWX，将 GCC 的 40+ 原子动作注册为 AWX Job Template，由 Java/Python 通过 `/api/v2/job_templates/{id}/launch/` 触发；**但建议高并发场景优先用轻量 `ansible-runner` Worker 集群**，延迟比 AWX 低 3~5 倍。

---

## 二、安全执行规范（严防命令注入与凭据泄露）

1. **只传结构化 `extravars` JSON，绝不拼 Shell**：
   ```python
   import ansible_runner

   def run_playbook_safe(job_id: str, playbook: str, host_ip: str, cred: dict, params: dict, event_cb):
       # 1. 临时内存目录存放私钥/inventory，执行完立即 shutil.rmtree 擦除
       inventory = {
           "all": {
               "hosts": {
                   host_ip: {
                       "ansible_user": cred["username"],
                       "ansible_ssh_private_key_file": cred.get("key_path"),
                       "ansible_become": True,
                   }
               }
           }
       }
       # 2. 参数严格作为 JSON dict 传给 Playbook，Playbook 内所有变量引用加 {{ var | quote }} 过滤器
       res = ansible_runner.run(
           private_data_dir=f"/tmp/gcc_run_{job_id}",
           playbook=playbook,
           inventory=inventory,
           extravars=params,
           event_handler=event_cb,
           quiet=True,
           timeout=120,
       )
       return res
   ```
2. **跳板机（Bastion）透传**：生产环境各物理机/网元禁止直连公网或办公网，统一在动态 Inventory 中注入 `ansible_ssh_common_args: '-o ProxyJump=bastion@<BASTION_IP>'`。

---

## 三、万台级高并发执行调优过程（`ansible.cfg` 与 Worker 池）

当同时对 **200~1,000 台**设备下发基线检查或批量自愈时，默认 Ansible 配置极慢（单台 3~5 秒握手），必须按以下 4 步调优：

### 第一步：开启 SSH Multiplexing 与 Pipelining（提速 5 倍）
`/etc/ansible/ansible.cfg` 核心调优配置：
```ini
[defaults]
host_key_checking = False
forks = 50                               # 单次并发进程数从默认 5 提至 50
gathering = smart                        # 开启 Fact 智能缓存，避免每次重复采集全量硬件信息
fact_caching = redis
fact_caching_connection = redis:6379:0:${REDIS_PASSWORD}
fact_caching_timeout = 3600
timeout = 15
strategy = linear                        # 对独立无依赖任务可切为 free 策略避免慢节点拖垮整批
callbacks_enabled = profile_tasks

[ssh_connection]
pipelining = True                        # 核心！减少每次 Task 的 SFTP 往返，速度翻倍
ssh_args = -o ControlMaster=auto -o ControlPersist=300s -o PreferredAuthentications=publickey -o ServerAliveInterval=30
retries = 1                              # 严格控制自动重试（自愈场景外层由 GCC 控制不重试）
```

### 第二步：Python Worker 集群按网络分区水平分片
- 每个网络分区/机房部署 1~2 个 `gcc-ansible-runner` 容器，绑定该分区的 Kafka 分区或专属调度标签；
- 单个 `8C/16G` Worker 容器跑 4 个并发 Runner 进程 × `forks=50`，可稳态支撑 **200 台并发 SSH / 500 台并行巡检**，耗时从分钟级压至 **3~8 秒**。

### 第三步：NETCONF 长连接复用（针对交换机）
- 针对华为/华三交换机，使用 `ncclient` 维护短时连接池或批量 `<edit-config>` RPC 提交，避免频繁新建 SSH 子系统触发交换机 VTY 通道耗尽（交换机 VTY 默认仅 5~15 个并发！）。

### 第四步：压测与瓶颈诊断
- 若执行耗时高：开启 `callbacks_enabled = profile_tasks` 定位卡在 `Gathering Facts` 还是目标脚本本身；对无需主机变量信息的动作直接在 Playbook 中设置 `gather_facts: false`，单次动作耗时可降至 **< 800ms**。

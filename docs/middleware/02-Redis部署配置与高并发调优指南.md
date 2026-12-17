# MW-02. Redis 7 部署配置与高并发调优指南

> **组件定位**：GCC 分布式 CI 互斥锁（`ERR_BUSY`）、JWT/统一认证会话缓存、角色权限与网格作用域缓存、策略冷却期（`cooldownMin`）与当日次数计数、厂商 Adapter 令牌桶限流、以及 SSE 实时作业日志 Stream。  
> **信创平替**：东方通 **TongRDS**、宝兰德 **BES Cache**、开源 **Valkey 7/8**（均兼容标准 RESP 协议与 Redisson）。

---

## 一、离线获取与高可用部署（Sentinel 主从哨兵模式）

### 1.1 离线镜像准备（联网机执行）
```bash
docker pull redis:7.2.6-alpine
docker save -o redis7-alpine.tar redis:7.2.6-alpine
```

### 1.2 单机测试与三节点 Sentinel 生产配置差异
- **四机实验网（测试阶段）**：在 Node 1 部署单实例 Redis 7（分配 4GB 内存），开启 AOF + RDB 混合持久化；
- **万台级生产阶段**：部署 1 主 2 从 + 3 Sentinel（或 3 主 3 从 Cluster），Java 端通过 Redisson `useSentinelServers()` 自动故障转移。

### 1.3 `redis.conf` 生产安全与基线配置
```ini
bind 0.0.0.0
protected-mode yes
port 6379
requirepass ${REDIS_STRONG_PASSWORD}
masterauth ${REDIS_STRONG_PASSWORD}

# 内存上限与淘汰策略（极其关键！）
maxmemory 8gb
# 注意：因为 Redis 同时存分布式锁和幂等窗口，禁止全库 allkeys-lru，防止误逐锁 Key！
# 策略：仅对显式设置了过期时间的缓存 Key 做 LRU，或拆分为两个独立实例：
# 实例 A（锁/会话/计数）：noeviction；实例 B（指标/拓扑缓存）：allkeys-lru
maxmemory-policy volatile-lru

# 混合持久化（兼顾重启速度与防丢数）
save 900 1
save 300 100
appendonly yes
appendfsync everysec
aof-use-rdb-preamble yes

# 禁用高危命令（等保加固）
rename-command FLUSHALL ""
rename-command FLUSHDB ""
rename-command CONFIG "GCC_SAFE_CFG_9912"
rename-command KEYS ""
```

---

## 二、GCC 核心业务 Key 设计规范（防 BigKey 与热 Key）

| 业务用途 | Key 命名格式 | 数据结构 | TTL / 并发控制 |
| :--- | :--- | :--- | :--- |
| **CI 分布式互斥锁** | `gcc:lock:ci:{ciId}` | String (Redisson RLock) | 30s + Watchdog 自动续期，释放不等待 |
| **策略冷却与日限流** | `gcc:pol:cool:{policyId}:{ciId}` | String (`1`) / AtomicLong | `cooldownMin * 60` 秒 / 当日零点过期 |
| **告警指纹滑动聚合** | `gcc:alm:fp:{fingerprint}` | Hash (`count`, `lastVal`, `lastAt`) | 300s 窗口刷新落库 |
| **作业实时步骤流** | `gcc:job:stream:{jobId}` | **Stream** (`MAXLEN ~ 500`) | 作业结束后设 `EXPIRE 3600` 自动回收 |
| **厂商接口令牌桶** | `gcc:ratelimit:{vendor}:{gridId}` | Redisson `RRateLimiter` | 例：ManageOne 严格设 25 req/min（留安全余量） |
| **用户权限与网格树** | `gcc:iam:perm:{userId}` | String (JSON) | 900s，权限变更时主动 DEL 失效 |

---

## 三、万台级高并发调优过程

### 第一步：宿主机内核参数调优（解决 Fork 阻塞与连接队列溢出）
在宿主机 `/etc/sysctl.conf` 中执行：
```ini
vm.overcommit_memory = 1                 # 允许 BGSAVE/AOF rewrite 内存写时复制，避免 fork 失败
net.core.somaxconn = 4096                # 放大 TCP 全连接队列（需同步调整 Redis tcp-backlog 4096）
```
关闭透明大页（THP），防止 Redis Fork 延迟飙升：
```bash
echo never > /sys/kernel/mm/transparent_hugepage/enabled
echo never > /sys/kernel/mm/transparent_hugepage/defrag
```

### 第二步：网络 I/O 与多线程调优（Redis 7 IO Threads）
```ini
tcp-backlog 4096
timeout 300
tcp-keepalive 60
io-threads 4                             # 设为物理机核心数的 50%~75%（如 8 核设 4）
io-threads-do-reads yes                  # 仅加速网络读写解析，核心命令仍保持单线程原子性
```

### 第三步：AOF 重写阻塞与慢查询治理
```ini
no-appendfsync-on-rewrite yes            # 防止 rewrite 磁盘忙碌期间主线程 fsync 卡顿
auto-aof-rewrite-percentage 100
auto-aof-rewrite-min-size 256mb
slowlog-log-slower-than 5000             # 记录 > 5ms 的慢命令
slowlog-max-len 512
```

### 第四步：Java Redisson 客户端调优（`application-prod.yml`）
- 锁看门狗默认 30s，避免业务长时间阻塞持锁；对于长耗时 Ansible 任务，采用**锁内状态占位（写入 `running_job_id` + 业务级心跳 TTL 120s）**而非全程占用 Redis Watchdog，释放网络压力。
- 压测验证命令：
  ```bash
  redis-cli -a $PASS --latency-history -i 1
  redis-cli -a $PASS --bigkeys
  redis-cli -a $PASS INFO stats | grep -E "instantaneous_ops_per_sec|rejected_connections|evicted_keys"
  ```
  **验收指标**：`evicted_keys == 0`（锁实例）、平均延迟 `< 1ms`、`rejected_connections == 0`。

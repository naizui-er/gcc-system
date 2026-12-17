# MW-01. PostgreSQL 16 离线部署配置与万台级调优指南

> **组件定位**：GCC 核心关系数据库（承载 5 级网格、10,000+ CI 与 JSONB 属性、拓扑边、告警台账、分区作业日志及 SM3 防篡改审计链）。  
> **信创平替**：openGauss 5.0+、人大金仓 KingbaseES V8/V9（PG 兼容模式）。

---

## 一、离线获取与部署方案（内网 x86_64）

### 1.1 离线镜像与安装包准备（联网机执行）
```bash
# 方式 A：容器化部署（推荐测试与标准生产）
docker pull postgres:16.4-alpine
docker pull edoburu/pgbouncer:v1.23.1-p1
docker save -o pg16-pgbouncer.tar postgres:16.4-alpine edoburu/pgbouncer:v1.23.1-p1

# 方式 B：物理机原生部署（麒麟/Rocky/Ubuntu 离线 RPM/DEB）
# Rocky/Kylin: dnf download --resolve postgresql16-server postgresql16-contrib pgbouncer
# Ubuntu: apt-get download postgresql-16 postgresql-contrib pgbouncer
```

### 1.2 容器化生产基线 `docker-compose.pg.yml`（内网导入后启动）
```yaml
services:
  postgres:
    image: postgres:16.4-alpine
    container_name: gcc-postgres
    restart: unless-stopped
    ports:
      - "5432:5432"
    environment:
      POSTGRES_DB: gcc_prod
      POSTGRES_USER: gcc_app
      POSTGRES_PASSWORD: ${PG_APP_PASSWORD}
      POSTGRES_INITDB_ARGS: "--encoding=UTF8 --locale=C.UTF-8"
      TZ: Asia/Shanghai
    volumes:
      - /data/gcc/pg/data:/var/lib/postgresql/data
      - /data/gcc/pg/conf/postgresql.conf:/etc/postgresql/postgresql.conf:ro
      - /data/gcc/pg/conf/pg_hba.conf:/etc/postgresql/pg_hba.conf:ro
    command: ["postgres", "-c", "config_file=/etc/postgresql/postgresql.conf", "-c", "hba_file=/etc/postgresql/pg_hba.conf"]
    shm_size: "4gb"
    ulimits:
      nofile: 65536

  pgbouncer:
    image: edoburu/pgbouncer:v1.23.1-p1
    container_name: gcc-pgbouncer
    restart: unless-stopped
    ports:
      - "6432:5432"
    environment:
      DATABASE_URL: "postgres://gcc_app:${PG_APP_PASSWORD}@postgres:5432/gcc_prod"
      POOL_MODE: transaction
      MAX_CLIENT_CONN: 2000
      DEFAULT_POOL_SIZE: 80
      RESERVE_POOL_SIZE: 20
      AUTH_TYPE: scram-sha-256
    depends_on:
      - postgres
```

---

## 二、安全与等保加固配置（`pg_hba.conf` & 审计防篡改）

1. **强制 SCRAM-SHA-256 与网段限制（`pg_hba.conf`）**：
```text
local   all             postgres                                peer
hostssl gcc_prod        gcc_app         10.20.0.0/16            scram-sha-256
host    gcc_prod        gcc_app         172.16.0.0/12           scram-sha-256
host    all             all             0.0.0.0/0               reject
```
2. **审计表防篡改权限收口（等保三级）**：
```sql
-- 撤销应用账号对审计流水表的 UPDATE/DELETE 权限，仅保留 INSERT/SELECT
REVOKE UPDATE, DELETE, TRUNCATE ON audit_logs FROM gcc_app;
-- 强制创建未来 12 个月分区（或配合 pg_partman 自动建分区）
CREATE TABLE audit_logs_2026_12 PARTITION OF audit_logs
    FOR VALUES FROM ('2026-12-01') TO ('2027-01-01');
CREATE TABLE job_steps_2026_12 PARTITION OF job_steps
    FOR VALUES FROM ('2026-12-01') TO ('2027-01-01');
```

---

## 三、万台级核心配置与调优过程（`postgresql.conf`）

> 以下以 **16C / 64GB RAM / NVMe SSD** 生产主机为例；若为测试节点（如 16C / 32GB 混合节点），按括号内比例缩放。

### 第一步：内存与连接池调优（防止 OOM 与连接风暴）
```ini
listen_addresses = '*'
max_connections = 500                    # 实际业务经 PgBouncer 6432 复用，后端保持 80~120 长连接
shared_buffers = 16GB                    # 物理内存的 25%（32GB 主机设 8GB）
effective_cache_size = 48GB              # 物理内存的 75%（32GB 主机设 24GB）
work_mem = 32MB                          # 供拓扑递归 CTE 与复杂排序使用（防高并发乘数过大）
maintenance_work_mem = 2GB               # 加速 GIN 索引创建与 VACUUM
huge_pages = try
```

### 第二步：WAL 与 Checkpoint 调优（应对告警风暴与批量 CMDB 入库写尖刺）
```ini
wal_level = replica
synchronous_commit = on                  # 审计与工单事务保强一致；纯指标流水不进 PG
wal_buffers = 64MB
min_wal_size = 2GB
max_wal_size = 16GB                      # 拉大 Checkpoint 间隔，消除刷盘 I/O 抖动
checkpoint_completion_target = 0.9       # 平滑刷盘
wal_compression = zstd                   # PG 16 支持 zstd WAL 压缩，节省 40% 磁盘写入
```

### 第三步：查询优化器与 SSD I/O 参数调优
```ini
random_page_cost = 1.1                   # NVMe/SSD 磁盘从默认 4.0 降至 1.1，优先走索引
effective_io_concurrency = 200
max_worker_processes = 16
max_parallel_workers_per_gather = 4
max_parallel_workers = 8
default_statistics_target = 200          # 提升 JSONB 与组合筛选统计直方图精度
```

### 第四步：JSONB、Autovacuum 与慢 SQL 监控调优
```ini
# 针对高频更新表（alarms, cis, outbox_events）提高 Autovacuum 频率防表膨胀
autovacuum = on
autovacuum_max_workers = 5
autovacuum_naptime = 15s
autovacuum_vacuum_scale_factor = 0.05    # 默认 0.2 太大，万行变更即触发清理
autovacuum_analyze_scale_factor = 0.02

# 慢查询与死锁观测
logging_collector = on
log_min_duration_statement = 500         # 记录 > 500ms 慢 SQL
log_lock_waits = on
deadlock_timeout = 1s
shared_preload_libraries = 'pg_stat_statements'
```

### 第五步：压测后验证与调优闭环命令
1. **检查表膨胀与索引命中率（目标 > 99%）**：
   ```sql
   SELECT relname, idx_scan, seq_scan, n_dead_tup
   FROM pg_stat_user_tables ORDER BY n_dead_tup DESC LIMIT 10;
   ```
2. **排查 Top 耗时 SQL**：
   ```sql
   SELECT calls, round(mean_exec_time::numeric, 2) AS avg_ms, left(query, 100)
   FROM pg_stat_statements ORDER BY total_exec_time DESC LIMIT 10;
   ```
3. **调优验证重点**：若 `alarms` 出现 `n_dead_tup` 堆积，在表级单独追加 `ALTER TABLE alarms SET (autovacuum_vacuum_scale_factor = 0.02);`；若 `cis.attrs` 查询慢，确认是否使用 `@>` 操作符命中 `idx_cis_attrs_gin`。

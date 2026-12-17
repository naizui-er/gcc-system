# MW-04. VictoriaMetrics 与 Prometheus 采集调优指南

> **组件定位**：承载万台设备（10,000+ CI × 30+ 指标，约 60万~300万 点/分钟）的实时指标存储、PromQL 曲线查询及 14 天动态基线回溯计算；Prometheus 负责以极低内存占用的 `Agent` 模式就近抓取各网络分区 Exporter 并推送至 VictoriaMetrics。  
> **信创平替**：TDengine 3.x、GreptimeDB（通过 Java `TimeSeriesClient` 接口切换）。

---

## 一、离线获取与部署方案

### 1.1 离线镜像准备
```bash
docker pull victoriametrics/victoria-metrics:v1.102.1
docker pull victoriametrics/vmalert:v1.102.1
docker pull prom/prometheus:v2.54.1
docker save -o vm-prom.tar victoriametrics/victoria-metrics:v1.102.1 victoriametrics/vmalert:v1.102.1 prom/prometheus:v2.54.1
```

### 1.2 核心部署架构（`VictoriaMetrics` + `vmalert` + 分区 `Prometheus Agent`）
```yaml
services:
  victoriametrics:
    image: victoriametrics/victoria-metrics:v1.102.1
    container_name: gcc-vm
    restart: unless-stopped
    ports:
      - "8428:8428"
    command:
      - "--storageDataPath=/vm-data"
      - "--retentionPeriod=90d"
      - "--search.maxQueryDuration=30s"
      - "--search.maxUniqueTimeseries=2000000"
      - "--memory.allowedPercent=65"
    volumes:
      - /data/gcc/vm:/vm-data

  vmalert:
    image: victoriametrics/vmalert:v1.102.1
    container_name: gcc-vmalert
    restart: unless-stopped
    command:
      - "--datasource.url=http://victoriametrics:8428"
      - "--notifier.url=http://alertmanager:9093"
      - "--rule=/etc/vmalert/rules/*.yml"
      - "--evaluationInterval=30s"
    volumes:
      - /data/gcc/vmalert/rules:/etc/vmalert/rules:ro

  prometheus-agent:
    image: prom/prometheus:v2.54.1
    container_name: gcc-prom-agent
    restart: unless-stopped
    command:
      - "--config.file=/etc/prometheus/prometheus.yml"
      - "--enable-feature=agent"           # 启用纯 Agent 模式，内存占用下降 70%
      - "--storage.agent.path=/prom-agent"
    volumes:
      - /data/gcc/prom/prometheus.yml:/etc/prometheus/prometheus.yml:ro
      - /data/gcc/prom/targets:/etc/prometheus/targets:ro
      - /data/gcc/prom/data:/prom-agent
```

---

## 二、GCC 标准化采集配置（HTTP SD 自动对接 CMDB）

不要手工维护 10,000 台设备的静态 YAML！在 `prometheus.yml` 中配置 **`http_sd_configs`** 直接拉取 GCC CMDB 已入库设备清单（按 `grid_id` 分片）：
```yaml
global:
  scrape_interval: 30s
  scrape_timeout: 10s
  external_labels:
    grid_id: "GRD-META-SH-CORE-A1"

remote_write:
  - url: "http://victoriametrics:8428/api/v1/write"
    queue_config:
      capacity: 50000
      max_shards: 32
      min_shards: 4
      max_samples_per_send: 5000
      batch_send_deadline: 5s

scrape_configs:
  - job_name: "gcc-node-exporter"
    http_sd_configs:
      - url: "http://gcc-core:8080/api/manage/sd/prometheus?typeCode=physical_server,vm&gridId=GRD-META-SH-CORE-A1"
        refresh_interval: 60s
        authorization:
          credentials: "${GCC_PROM_SD_TOKEN}"
    # 指标精简：只采集并留存核心所需指标，拒绝无用高基数指标撑爆时序库
    metric_relabel_configs:
      - source_labels: [__name__]
        regex: "(node_cpu_seconds_total|node_memory_MemAvailable_bytes|node_memory_MemTotal_bytes|node_filesystem_avail_bytes|node_filesystem_size_bytes|node_network_receive_bytes_total|node_network_transmit_bytes_total|up)"
        action: keep
```

---

## 三、万台级（60万~300万 点/分钟）调优过程

### 第一步：控制基数爆炸（Cardinality Control）—— 万台架构第一原则
- **现象**：10,000 台 Linux 服务器若全量放开 `node_exporter` 默认指标（含大量虚拟网卡/systemd unit/tmpfs 挂载点），每台可达 800+ 时间序列，总量达 **800 万序列**，极易拖垮查询。
- **调优手段**：
  1. 在 `node_exporter` 启动参数屏蔽无用 collector（`--no-collector.systemd --no-collector.arp` 或按需开启）；
  2. 在 Prometheus Agent `metric_relabel_configs` 做**白名单过滤**（保留 GCC 标准指标集对应的底层指标），使单台活跃时间序列稳定控制在 **60~100 条/台**（万台总序列控制在 **100 万以内**）。

### 第二步：Remote Write 分片并发与断网缓存调优
- 当 VictoriaMetrics 短暂重启或跨机房网络波动时，`Prometheus Agent` 依赖 WAL 缓存。
- 调优 `queue_config.max_shards=32` 与 `max_samples_per_send=5000`，单 Agent 可稳定推送 **10万+ 采样点/秒**；超过 3,000 台时按网络分区部署多个 Agent 实例水平分片。

### 第三步：VictoriaMetrics 内存与动态基线查询调优
- `--memory.allowedPercent=65` 确保不抢占同机其他服务内存；
- 开启 `-dedup.minScrapeInterval=30s`（若配双活双采架构时自动去重）；
- GCC 每日夜间批量计算 14 天动态基线时，采用 `vmalert` 预聚合 **Recording Rules**（每 5 分钟预计算一次 `avg_over_time` / `quantile_over_time(0.95, ...)`），避免前端打开大屏或告警详情抽屉时现场扫描 14 天原始数据造成 CPU 尖刺。

### 第四步：验证指标
访问 `http://<VM_IP>:8428/metrics` 检查：
- `vm_rows_added_per_second`（正常万台稳态约 10,000~25,000 rows/s）；
- `vm_slow_row_inserts_total` 与 `vm_concurrent_insert_limit_reached_total` 应为 `0`；
- 查询过去 24 小时单台指标 P99 耗时 `< 80ms`。

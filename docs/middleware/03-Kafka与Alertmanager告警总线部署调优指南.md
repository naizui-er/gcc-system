# MW-03. Apache Kafka（KRaft）与 Alertmanager 告警总线部署调优指南

> **组件定位**：万台级告警风暴（1,000+ 条/秒）的缓冲削峰总线、自动化作业派发队列、异步审计写入队列；Alertmanager 负责云原生/主机指标告警的分组、静默与抑制后通过标准 Webhook 推入 GCC。  
> **信创平替**：Apache RocketMQ 5.x、东方通 **TongLINK/Q**。

---

## 一、离线获取与部署（Kafka 3.7 KRaft 无 ZooKeeper 模式）

### 1.1 离线镜像准备
```bash
docker pull apache/kafka:3.7.1
docker pull prom/alertmanager:v0.27.0
docker save -o kafka-alertmanager.tar apache/kafka:3.7.1 prom/alertmanager:v0.27.0
```

### 1.2 Kafka KRaft 单节点测试 / 3 节点生产部署核心配置
```yaml
services:
  kafka:
    image: apache/kafka:3.7.1
    container_name: gcc-kafka
    restart: unless-stopped
    ports:
      - "9092:9092"
    environment:
      KAFKA_NODE_ID: 1
      KAFKA_PROCESS_ROLES: broker,controller
      KAFKA_LISTENERS: PLAINTEXT://0.0.0.0:9092,CONTROLLER://0.0.0.0:9093
      KAFKA_ADVERTISED_LISTENERS: PLAINTEXT://${HOST_IP}:9092
      KAFKA_CONTROLLER_LISTENER_NAMES: CONTROLLER
      KAFKA_LISTENER_SECURITY_PROTOCOL_MAP: CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT
      KAFKA_CONTROLLER_QUORUM_VOTERS: "1@${HOST_IP}:9093" # 3节点生产填写 "1@ip1:9093,2@ip2:9093,3@ip3:9093"
      KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: 1          # 生产3节点改为 3
      KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR: 1  # 生产3节点改为 3
      KAFKA_LOG_DIRS: /var/lib/kafka/data
      KAFKA_HEAP_OPTS: "-Xms4g -Xmx4g"
    volumes:
      - /data/gcc/kafka:/var/lib/kafka/data
```

### 1.3 GCC 核心 Topic 规划

| Topic 名称 | 分区数 | 分区键（Partition Key） | 保留期 | 作用说明 |
| :--- | :--- | :--- | :--- | :--- |
| `gcc.alarm.ingest` | **12** | `fingerprint` | 72h | 告警风暴缓冲；同指纹固定落同一分区保证时序与聚合无锁冲突 |
| `gcc.job.dispatch` | **12** | `gridId` | 24h | 下发给 Python Worker 集群的自动化执行指令 |
| `gcc.job.result` | **6** | `jobId` | 72h | Worker 回传执行完成事件，驱动后置指标核验与 ECC 上报 |
| `gcc.audit.append` | **1**（或按 `gridId` 分区） | `gridId` | 168h | 串行化审计链写入，彻底消除 `prevHash -> hash` 并发竞争 |

---

## 二、Alertmanager 标准配置与 GCC Webhook 对接

`alertmanager.yml` 关键配置（内置告警分组、收敛与按元网格标签路由）：
```yaml
global:
  resolve_timeout: 5m

route:
  group_by: ['grid_id', 'alertname', 'ci_ip']
  group_wait: 10s          # 10秒内同设备同告警合并推送，直接减少 80% 抖动
  group_interval: 1m
  repeat_interval: 1h
  receiver: 'gcc-alarm-webhook'

# 拓扑根因抑制规则：节点彻底失联(NodeDown)时抑制其上所有实例/磁盘派生告警
inhibit_rules:
  - source_matchers: [alertname="HostDown"]
    target_matchers: [severity=~"major|minor|warning"]
    equal: ['grid_id', 'ci_ip']

receivers:
  - name: 'gcc-alarm-webhook'
    webhook_configs:
      - url: 'http://gcc-gateway:8080/api/monitor/alarms/ingest'
        send_resolved: true
        max_alerts: 50
        http_config:
          bearer_token: '${GCC_ALERTMANAGER_SVC_TOKEN}'
```

---

## 三、万台级高并发调优过程

### 第一步：Kafka 吞吐与压缩调优（应对 1,000+ msg/s 风暴）
```properties
num.network.threads=8
num.io.threads=16
compression.type=lz4                     # JSON 告警压缩率 > 70%，极大降低磁盘与网卡压力
log.flush.interval.messages=10000
log.retention.bytes=53687091200          # 单分区/节点上限保护（50GB），防磁盘写满宕机
unclean.leader.election.enable=false     # 禁止脏选主，保工单与作业指令不丢失
min.insync.replicas=2                    # 3节点生产配 acks=all + min.insync.replicas=2
```

### 第二步：Spring Kafka 生产者与批量消费者调优
- **生产者（Ingest 接口）**：`linger.ms=10`、`batch-size=65536`、`compression-type=lz4`、`acks=1`（告警） / `acks=all`（作业与审计）。
- **消费者（告警落库引擎）**：开启 `type: batch` 批量消费（`max-poll-records: 200`），每批次在内存中先按 `fingerprint` 合并再执行 PostgreSQL `INSERT ... ON CONFLICT DO UPDATE`，可将万台风暴下的 DB 写入 TPS 压缩 **10~20 倍**。

### 第三步：压测与积压监控指标
使用 `kafka-consumer-groups.sh --describe --group gcc-alarm-consumer` 观测 `LAG`（消费延迟）：
- 目标：**3,000 条/秒 突发写入持续 60 秒后，消费组 `LAG` 在 15 秒内清零**；若出现持续积压，按 CPU 核数同步扩容 `gcc.alarm.ingest` 分区数与 Spring Kafka `concurrency` 线程数（保持 `concurrency <= 分区数`）。

# MW-05. Zabbix 7.0 LTS 部署配置与万台网元带外调优指南

> **组件定位**：在 GCC 新建网格基准套件中，专门承接**物理网络设备（SNMPv3 / SNMP Trap / LLDP 发现）**与**物理服务器带外硬件传感器（IPMI / BMC / Redfish）**，与 VictoriaMetrics/Prometheus（带内主机、数据库、K8s）形成互补。  
> **信创平替**：夜莺 Nightingale + Categraf（SNMP/IPMI 插件），通过 GCC Adapter 标准接口解耦。

---

## 一、离线获取与部署方案

### 1.1 离线镜像准备（PostgreSQL 复用主库独立库 `zabbix`）
```bash
docker pull zabbix/zabbix-server-pgsql:alpine-7.0-latest
docker pull zabbix/zabbix-web-nginx-pgsql:alpine-7.0-latest
docker pull zabbix/zabbix-proxy-sqlite3:alpine-7.0-latest
docker pull zabbix/zabbix-snmptraps:alpine-7.0-latest
docker save -o zabbix7-bundle.tar \
  zabbix/zabbix-server-pgsql:alpine-7.0-latest \
  zabbix/zabbix-web-nginx-pgsql:alpine-7.0-latest \
  zabbix/zabbix-proxy-sqlite3:alpine-7.0-latest \
  zabbix/zabbix-snmptraps:alpine-7.0-latest
```

### 1.2 核心 Docker Compose 部署片段
```yaml
services:
  zabbix-server:
    image: zabbix/zabbix-server-pgsql:alpine-7.0-latest
    container_name: gcc-zabbix-server
    restart: unless-stopped
    ports:
      - "10051:10051"
    environment:
      DB_SERVER_HOST: postgres
      POSTGRES_USER: zabbix
      POSTGRES_PASSWORD: ${ZABBIX_DB_PASS}
      POSTGRES_DB: zabbix
      # --- 万台级关键调优参数注入 ---
      ZBX_STARTPOLLERS: 40
      ZBX_STARTPOLLERSUNREACHABLE: 10
      ZBX_STARTPINGERS: 10
      ZBX_STARTIPMIPOOLLERS: 16
      ZBX_STARTPREPROCESSORS: 16
      ZBX_STARTLLDPROCESSORS: 8
      ZBX_STARTTRAPPERS: 15
      ZBX_CACHESIZE: 1G
      ZBX_HISTORYCACHESIZE: 512M
      ZBX_HISTORYINDEXCACHESIZE: 256M
      ZBX_TRENDCACHESIZE: 256M
      ZBX_VALUECACHESIZE: 512M
      ZBX_TIMEOUT: 10
      TZ: Asia/Shanghai

  zabbix-web:
    image: zabbix/zabbix-web-nginx-pgsql:alpine-7.0-latest
    container_name: gcc-zabbix-web
    restart: unless-stopped
    ports:
      - "8081:8080"
    environment:
      ZBX_SERVER_HOST: zabbix-server
      DB_SERVER_HOST: postgres
      POSTGRES_USER: zabbix
      POSTGRES_PASSWORD: ${ZABBIX_DB_PASS}
      POSTGRES_DB: zabbix
      PHP_TZ: Asia/Shanghai
```

---

## 二、SNMPv3 / 带外 IPMI 与 GCC 标准 Webhook 配置

### 2.1 网络交换机 & 带外 BMC 自动发现规则
1. **SNMPv3 采集模板**：在 Zabbix `Data collection -> Templates` 为交换机绑定 `Generic by SNMP`（接口流量 `ifHCInOctets`/`ifHCOutOctets`、端口状态、光模块光功率、`lldpRemSysName` 邻居发现），全局宏配置 `{$SNMP_USER}`、`{$SNMP_AUTH_PASS}`（SHA256）、`{$SNMP_PRIV_PASS}`（AES128）。
2. **IPMI/Redfish 带外模板**：
   - 在 Zabbix 主机配置添加 **IPMI 接口**（指向各物理机独立 BMC 管理口 IP，端口 `623`，认证算法 `RMCP+`），关联 `Chassis by IPMI` 模板（监控电源功率、风扇转速、CPU 温度、内存 ECC 纠错）。
   - Redfish（HTTPS 443）可通过 Zabbix 7 HTTP Agent 模板或 Python Adapter 定时拉取 `/redfish/v1/Systems/1` 获取硬件 S/N 与健康状态。

### 2.2 Zabbix Media Type Webhook 直推 GCC
在 Zabbix `Alerts -> Media types -> Create media type`（类型选 `Webhook`），配置调用 GCC `/api/monitor/alarms/ingest`：
```javascript
// Zabbix Webhook JS 脚本核心转换逻辑（直接对齐 GCC 第 3.3 节标准告警契约）
var params = JSON.parse(value);
var req = new HttpRequest();
req.addHeader('Content-Type: application/json');
req.addHeader('Authorization: Bearer ' + params.gcc_token);

var sevMap = { '5': 'critical', '4': 'major', '3': 'minor', '2': 'warning', '1': 'warning', '0': 'warning' };
var payload = {
    externalSource: 'zabbix_newborn',
    externalAlarmId: params.event_id,
    fingerprint: 'fp-zbx-' + params.host_ip + '-' + params.trigger_id,
    gridId: params.grid_id || 'GRD-META-SH-CORE-A1',
    ciRef: { externalId: params.host_id, ciIp: params.host_ip, ciName: params.host_name },
    level: sevMap[params.severity] || 'minor',
    status: params.event_value === '1' ? 'firing' : 'resolved',
    title: params.trigger_name,
    description: params.event_opdata || params.trigger_name,
    metricName: params.item_key,
    metricValue: parseFloat(params.item_value) || 0,
    threshold: 0,
    occurredAt: new Date().toISOString()
};
var resp = req.post(params.gcc_ingest_url, JSON.stringify(payload));
if (req.getStatus() >= 300) throw 'GCC Webhook error: ' + resp;
return 'OK';
```

---

## 三、万台网元与带外设备调优过程

### 第一步：必须引入 Zabbix Proxy 分片（万台设备铁律）
- **单台 Zabbix Server 直采万台 SNMP/IPMI 必垮**：SNMP 同步等待、IPMI 传感器轮询与不可达设备超时会耗尽 Poller。
- **架构调优**：**每 1,500~2,500 台物理设备/网元部署 1 个 Zabbix Proxy**（如按机房/网络分区部署），Proxy 本地使用 SQLite/PG 缓存并压缩后批量异步上报 Zabbix Server，同时消除跨防火墙大量管理端口暴露。

### 第二步：Bulk SNMP 与不可达超时调优
- 所有交换机 SNMP 接口必须勾选 **`Use combined requests (Bulk)`**（一次请求拉取 128 个 OID，性能提升 **10 倍+**）；
- 若某些设备偶尔丢包，将 `StartPollersUnreachable` 调高（占总 Poller 约 20%），防止不可达设备卡死正常设备采集队列；
- `Timeout=5~10s`、`UnavailableDelay=60s`，避免频繁探测死节点。

### 第三步：Zabbix 7 异步 Poller（`StartAgentPollers` / `StartHTTPPollers`）与缓存队列监控
Zabbix 7.0 新增原生异步并发 Poller（基于 libevent/c-ares）：
- 启用 `StartHTTPAgentPollers=10` 支撑大量 Redfish HTTPS 接口异步拉取；
- 在 Zabbix 内部监控页持续观察 **`Zabbix data gathering process busy %`、`History write cache % used`、`Value cache % used`**，所有队列繁忙度长期应低于 **60%**；若超过 **75%**，对应翻倍该进程数或缓存大小，并在 PostgreSQL 端启用 **Zabbix Housekeeper 配合 TimescaleDB/PG 分区**（关闭全表 `DELETE FROM history` 改用按天 `DROP PARTITION`）。

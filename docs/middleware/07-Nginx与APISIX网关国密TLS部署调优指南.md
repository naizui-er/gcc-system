# MW-07. Nginx / Apache APISIX 网关国密 TLS 部署调优指南

> **组件定位**：GCC 统一安全接入网关，承担 Vue 3 静态资源托管、高并发 API 反向代理、SSE 实时日志流透传、南向 Webhook 限流保护、以及**国密 TLCP（SM2 双证书 + SM3 + SM4）与标准 TLS 1.3 双栈支持**。  
> **信创平替**：东方通 **TongHttpServer**、宝兰德 **BES WebServer**、**Apache APISIX + Tongsuo（铜锁国密密码库）**。

---

## 一、离线获取与国密版本选型

### 1.1 方案选型说明
- **开发与常规内网测试**：使用标准 `nginx:1.26-alpine` 或 `apache/apisix:3.9.1-debian`（支持标准 TLS 1.2/1.3 + 限流 + Vue SPA 路由）。
- **等保三级与国密强制验收环境**：选用内置 **Tongsuo（原 BabaSSL）** 的 **Tengine / Nginx-Tongsuo / APISIX 国密版**，同时支持标准浏览器 TLS 1.3 与国密浏览器（如奇安信/360/红莲花国密版）**TLCP 双证书握手（签名证书 + 加密证书）**。

### 1.2 离线镜像准备
```bash
# 标准网关离线打包
docker pull nginx:1.26.2-alpine
docker save -o nginx-1.26.tar nginx:1.26.2-alpine

# 若需 APISIX 网关（含限流/JWT/Prometheus 插件）
docker pull apache/apisix:3.9.1-debian
docker save -o apisix-3.9.tar apache/apisix:3.9.1-debian
```

---

## 二、Nginx 核心配置（Vue 3 + Spring Boot + SSE + 国密双证书示例）

### 2.1 主配置文件 `/etc/nginx/conf.d/gcc.conf`
```nginx
# 限流区定义：防止 Webhook 告警风暴或暴力登录打垮 Java 核心服务
limit_req_zone $binary_remote_addr zone=auth_limit:10m rate=10r/s;
limit_req_zone $binary_remote_addr zone=ingest_limit:20m rate=500r/s;

upstream gcc_core_backend {
    least_conn;
    server gcc-core-1:8080 max_fails=3 fail_timeout=15s;
    # 生产双活追加 server gcc-core-2:8080 max_fails=3 fail_timeout=15s;
    keepalive 256;
}

server {
    listen 443 ssl http2;
    # 国密 TLCP 监听（基于 Tongsuo/Tengine 编译版本时启用以下两行）：
    # listen 443 ssl;
    # enable_ntls on;
    # ssl_sign_certificate     /etc/nginx/certs/sm2_sign.crt;
    # ssl_sign_certificate_key /etc/nginx/certs/sm2_sign.key;
    # ssl_enc_certificate      /etc/nginx/certs/sm2_enc.crt;
    # ssl_enc_certificate_key  /etc/nginx/certs/sm2_enc.key;

    ssl_certificate      /etc/nginx/certs/gcc_rsa_or_ecc.crt;
    ssl_certificate_key  /etc/nginx/certs/gcc_rsa_or_ecc.key;
    ssl_protocols        TLSv1.2 TLSv1.3;
    ssl_ciphers          ECDHE-SM4-GCM-SM3:ECDHE-ECDSA-AES128-GCM-SHA256:ECDHE-RSA-AES128-GCM-SHA256;
    ssl_session_cache    shared:SSL:50m;
    ssl_session_timeout  10m;

    # 等保三级安全响应头
    add_header X-Frame-Options "SAMEORIGIN" always;
    add_header X-Content-Type-Options "nosniff" always;
    add_header Strict-Transport-Security "max-age=31536000; includeSubDomains" always;
    server_tokens off;

    # 1. Vue 3 前端静态资源托管（彻底本地化无外网 CDN）
    root /usr/share/nginx/html;
    index index.html;

    location /assets/ {
        expires 30d;
        add_header Cache-Control "public, immutable";
    }

    location / {
        try_files $uri $uri/ /index.html;
    }

    # 2. 登录认证接口严格限流防爆破
    location /api/iam/auth/ {
        limit_req zone=auth_limit burst=20 nodelay;
        proxy_pass http://gcc_core_backend;
        include /etc/nginx/conf.d/proxy_common.inc;
    }

    # 3. 告警接入 Webhook 突发缓冲通道
    location /api/monitor/alarms/ingest {
        limit_req zone=ingest_limit burst=1500 nodelay;
        proxy_pass http://gcc_core_backend;
        include /etc/nginx/conf.d/proxy_common.inc;
    }

    # 4. SSE 实时作业日志流专用代理（必须关闭 proxy_buffering，否则实时日志会卡死直到结束才吐出！）
    location ~ ^/api/control/jobs/.+/stream$ {
        proxy_pass http://gcc_core_backend;
        proxy_http_version 1.1;
        proxy_set_header Connection "";
        proxy_buffering off;
        proxy_cache off;
        chunked_transfer_encoding on;
        proxy_read_timeout 3600s;
    }

    # 5. 通用后端 API
    location /api/ {
        proxy_pass http://gcc_core_backend;
        include /etc/nginx/conf.d/proxy_common.inc;
    }
}
```

`/etc/nginx/conf.d/proxy_common.inc`：
```nginx
proxy_http_version 1.1;
proxy_set_header Connection "";
proxy_set_header Host $host;
proxy_set_header X-Real-IP $remote_addr;
proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
proxy_set_header X-Forwarded-Proto $scheme;
proxy_connect_timeout 5s;
proxy_read_timeout 60s;
client_max_body_size 16m;
```

---

## 三、万台级高并发调优过程

### 第一步：Worker 与文件描述符调优（`/etc/nginx/nginx.conf`）
```nginx
worker_processes auto;
worker_rlimit_nofile 65535;
events {
    use epoll;
    worker_connections 16384;
    multi_accept on;
}
http {
    sendfile on;
    tcp_nopush on;
    tcp_nodelay on;
    keepalive_timeout 65;
    keepalive_requests 10000;
    gzip on;
    gzip_min_length 1024;
    gzip_types application/javascript text/css application/json;
}
```

### 第二步：长连接复用防止 `TIME_WAIT` 端口耗尽
- **核心问题**：万台告警推入 + 前端高频轮询下，Nginx 到 Java 后端若采用短连接会导致大量 `TIME_WAIT` 耗尽临时端口。
- **调优方案**：在 `upstream` 配置 `keepalive 256` 并强制 `proxy_http_version 1.1; proxy_set_header Connection "";`；同时宿主机设置 `net.ipv4.tcp_tw_reuse = 1` 与 `net.ipv4.ip_local_port_range = 1024 65000`。

### 第三步：压测与网关指标验证
使用内网 `wrk` 或 `k6` 对 `/api/monitor/alarms/ingest` 与 `/assets/` 压测：
- 静态资源 P99 `< 10ms`；
- 2,000 QPS API 代理下 `ss -ant | grep TIME-WAIT | wc -l` 应保持低位平稳，Nginx `error.log` 无 `no live upstreams` 或 `worker_connections are not enough` 告警。

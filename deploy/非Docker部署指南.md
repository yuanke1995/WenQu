# 问渠（WenQu）非 Docker 部署指南

面向**不使用 Docker** 的 Linux 宿主机（Ubuntu 24.04 LTS 为例）部署：后端 `java -jar` + systemd 托管，MySQL 8 与 Redis Stack 宿主机安装，前端静态产物交由 Nginx 托管并反代后端。

Docker Compose 部署见 [`deploy/deployment-guide.html`](deployment-guide.html)。Kubernetes 部署见 [`deploy/helm/wenqu/`](helm/wenqu/)。

> 核心结论先说在前面：**必装的只有 MySQL 8 与 Redis Stack 两件中间件**。
> Meilisearch、沙盒、OCR、SearXNG、浏览器操作 MCP、Web Push、LibreOffice 都是可选项——不装时对应能力明确不可用或自动降级，问答、知识库、智能体主链路照常工作，**无需任何额外配置**。

---

## 1. 部署架构

```mermaid
flowchart LR
    B[浏览器] -->|HTTP :80| N[Nginx<br/>静态 /var/www/wenqu<br/>反代 /api/ → 127.0.0.1:8090]
    N --> A[问渠后端<br/>java -jar wenqu.jar<br/>127.0.0.1:8090，context-path /ai]
    A --> M[(MySQL 8<br/>127.0.0.1:3306<br/>业务数据)]
    A --> R[(Redis Stack<br/>127.0.0.1:6379<br/>向量索引 / 会话状态 / 广播 / 锁)]
    A -. 可选 .-> ME[Meilisearch :7700<br/>关键词引擎]
    A -. 可选 .-> S[沙盒 provisioner :8002<br/>真沙盒本身依赖 Docker]
    A -. 可选 .-> O[OCR 服务<br/>PP-Structure / MinerU]
    A -. 可选 .-> X[自建 SearXNG :8888]
```

### 组件清单

| 组件 | 是否必须 | 作用 | 不装的后果 |
| --- | --- | --- | --- |
| JDK 17 | 必须 | 运行时（构建另需 Maven，或换机器构建后拷 jar） | 无法启动 |
| MySQL 8 | 必须 | 全部业务数据（库 `wenqu_ai`，表结构由 Flyway 启动时自动创建） | 无法启动 |
| Redis Stack | 必须 | 向量检索（RediSearch）、框架会话状态、配置广播、分布式锁、限流 | **应用启动直接失败**（不降级）。注意必须是带 RediSearch 模块的 Stack 版，普通 `redis-server` 缺模块启动必挂 |
| Nginx | 必须（对外入口） | 托管前端静态产物 + 反代后端（含 SSE 关缓冲） | 只能本机直连 8090 |
| Meilisearch | 可选 | 关键词召回（中文分词 + 相关度），默认引擎为 MySQL LIKE | 无影响，自动用 MySQL LIKE（零依赖，全表扫描慢一些） |
| 沙盒 provisioner | 可选 | 隔离容器内执行命令 / 读写文件 / `run_code` / 工作流代码节点 | 沙盒相关能力不可用；问答、文件工具（落宿主会话临时目录）照常 |
| OCR 服务 | 可选 | 扫描件版面解析（PP-StructureV3 / MinerU） | 扫描 PDF 走知识库绑定的视觉模型 |
| 联网搜索 | 可选 | 商业 API（博查 / Tavily）为零安装；SearXNG 为自建方案 | 联网搜索工具不可用 |
| 浏览器操作 MCP | 可选 | 平台级浏览器自动化工具 | 界面显示未连接，调用明确失败 |
| Web Push（VAPID） | 可选 | 浏览器系统级通知 | 仅站内通知，不推送系统通知 |
| LibreOffice | 可选 | 文档处理里的「转 PDF / 渲染 PNG」 | 这两类转换明确报错，其它文档处理正常 |
| 本机执行器 | 可选 | 用户电脑上的工作区文件读写 / 本机命令 | 工作区文件能力不可用（不影响知识库问答） |

**当前版本只支持单副本部署**（`WENQU_DEPLOYMENT_MODE=single`，设 `multi` 启动即 fail-fast）。因此本指南的目录、密钥、Redis 均按单机单进程规划。

---

## 2. 服务器准备

建议 4 核 4GB / 60GB SSD 起步；2C2G 精简方案见 §8。防火墙只放行 `22`（SSH）与 `80`（Web）；`8090 / 3306 / 6379 / 7700 / 8002` 一律不对外放行。

部署目录约定（可按实际调整，下文以此为例）：

```text
/opt/wenqu
├── app/wenqu.jar          # 后端可执行 jar
├── data/                  # AI_IMAGES_DIR：上传原文件、图片、产物、secret/{rsa/vN.key}
├── user-data/             # 记忆、技能、聊天临时目录、沙盒宿主卷
├── logs/                  # 应用日志 wenqu.log
└── src/                   # 仓库源码（仅构建机需要；也用于升级时的 git pull）
/var/www/wenqu/            # 前端构建产物（dist/）
/etc/wenqu/wenqu.env       # 生产环境变量（权限 600，不入库）
```

```bash
sudo useradd -r -m -s /usr/bin/bash wenqu
sudo mkdir -p /opt/wenqu/{app,data,user-data,logs,src} /etc/wenqu /var/www/wenqu
sudo chown -R wenqu:wenqu /opt/wenqu
```

---

## 3. 安装必装组件（宿主机）

### 3.1 JDK 17（运行 + 构建）

```bash
sudo apt-get update
sudo apt-get install -y openjdk-17-jdk-headless maven git nginx
java -version          # 确认 17.x
mvn -version
```

> 只运行不构建的机器装 `openjdk-17-jre-headless` 即可；构建机还需要 Maven 与 Node.js（见 §4）。

### 3.2 MySQL 8

```bash
sudo apt-get install -y mysql-server
sudo systemctl enable --now mysql
```

建库（**库要预先存在**，表结构由应用首次启动的 Flyway 自动创建）：

```sql
CREATE DATABASE wenqu_ai DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
-- 建议为应用单独建账号（也可用 root，生产不推荐）
CREATE USER 'wenqu'@'127.0.0.1' IDENTIFIED BY '强密码';
GRANT ALL PRIVILEGES ON wenqu_ai.* TO 'wenqu'@'127.0.0.1';
FLUSH PRIVILEGES;
```

并发较高时确认 `max_connections` 足够（应用侧 `DB_POOL_MAX` 默认 40）：

```ini
# /etc/mysql/mysql.conf.d/wenqu.cnf
[mysqld]
max_connections = 500
```

```bash
sudo systemctl restart mysql
```

### 3.3 Redis Stack（含 RediSearch 模块，硬依赖）

应用使用 Redis Stack 的向量检索与框架会话状态，**连不上或缺少 RediSearch 模块都会启动失败**。用 Redis 官方仓库安装 `redis-stack-server`（不要只装发行版自带的 `redis-server`）：

```bash
curl -fsSL https://packages.redis.io/gpg | sudo gpg --dearmor -o /usr/share/keyrings/redis-archive-keyring.gpg
echo "deb [signed-by=/usr/share/keyrings/redis-archive-keyring.gpg] https://packages.redis.io/deb $(lsb_release -cs) main" \
  | sudo tee /etc/apt/sources.list.d/redis.list
sudo apt-get update
sudo apt-get install -y redis-stack-server
sudo systemctl enable --now redis-stack-server

# 验证：能看到 search 模块
redis-cli -h 127.0.0.1 -p 6379 MODULE LIST | grep -i search
```

若对外网卡有暴露风险，给 Redis 配密码并让它只监听 `127.0.0.1`（应用侧对应 `REDIS_PASSWORD`）：

```ini
# /etc/redis-stack.conf 追加
bind 127.0.0.1
requirepass 你的Redis密码
```

```bash
sudo systemctl restart redis-stack-server
```

---

## 4. 构建与部署产物

> 构建机需要 Node.js **≥22.12（或 20.19+）**，可只用 `.nvmrc` 固定的 22 LTS；Node 18 构建前端会直接失败。

### 4.1 后端

```bash
cd /opt/wenqu/src
# 国内网络可加 -s deploy/maven-settings.xml 走阿里云 Maven 镜像
mvn -s deploy/maven-settings.xml clean package -DskipTests
cp target/wenqu.jar /opt/wenqu/app/wenqu.jar
```

### 4.2 前端

```bash
cd /opt/wenqu/src/web
nvm use                       # 或确保 node -v ≥22.12 / ≥20.19
npm ci
npm run build                 # 产物在 web/dist（默认给 4GB 堆，内存小可设 WENQU_BUILD_HEAP_MB）
sudo cp -r dist/* /var/www/wenqu/
```

---

## 5. 生产环境变量与启动

### 5.1 环境变量文件 `/etc/wenqu/wenqu.env`

**必填项**

```bash
# 非 local profile：生产必须显式指定，否则缺少 AI_JWT_SECRET 时会走 local 行为（临时随机密钥，重启全员掉登录）
SPRING_PROFILES_ACTIVE=prod
# 登录令牌签名密钥：≥32 位随机串，生成：openssl rand -base64 48
AI_JWT_SECRET=请替换为32位以上随机串
# 数据库密码（缺失会启动失败）
DB_PASSWORD=你的数据库密码
```

**基础设施（有默认值，按实际调整）**

```bash
SERVER_ADDRESS=127.0.0.1        # 后端只绑回环，外部只能经 Nginx 访问（务必设置）
TZ=Asia/Shanghai                # 智能体/工作流定时任务按此时区求值
DB_HOST=127.0.0.1
DB_PORT=3306
DB_NAME=wenqu_ai
DB_USERNAME=wenqu
DB_POOL_MAX=40
REDIS_HOST=127.0.0.1
REDIS_PORT=6379
REDIS_PASSWORD=
REDIS_DB=0
REDIS_POOL_MAX=64
```

**数据目录（建议全部写绝对路径）**

```bash
AI_IMAGES_DIR=/opt/wenqu/data                  # 数据根目录：源文件/图片/产物/密钥
AI_SECRETS_DIR=/opt/wenqu/data/secret          # RSA 密钥环目录（默认 {AI_IMAGES_DIR}/secret）
AI_AGENTSCOPE_STATE_DIR=/opt/wenqu/user-data/agentscope   # 个人记忆 MEMORY.md、日账、plans、会话归档
WENQU_SKILLS_USERS_DIR=/opt/wenqu/user-data/skills-users  # 用户自装技能
LOG_DIR=/opt/wenqu/logs                        # 应用日志
```

**JVM 与运行时**

```bash
JAVA_OPTS=-Xms512m -Xmx6g -Dreactor.schedulers.defaultBoundedElasticSize=128
# 小内存机器下调，例如 -Xms128m -Xmx1400m，同时下调 DB_POOL_MAX / REDIS_POOL_MAX
```

**以下均为可选**（默认不配即可，不启用对应能力）：

```bash
# —— 可选：Meilisearch 关键词引擎（不配 = MySQL LIKE）——
# AI_KEYWORD_ENGINE=meilisearch
# AI_MEILI_BASE_URL=http://127.0.0.1:7700
# AI_MEILI_KEY=你的MeiliMasterKey（≥16字节）
# AI_MEILI_INDEX=wenqu-chunks

# —— 可选：沙盒（不配 = 不启用；真沙盒需另跑 provisioner，其本身依赖 Docker）——
# SANDBOX_PROVISIONER_URL=http://127.0.0.1:8002
# SANDBOX_PROVISIONER_TOKEN=与provisioner一致的令牌（≥32字符）
# SANDBOX_CALLBACK_BASE_URL=http://<沙盒容器可达的本机地址>:8090/ai
# SANDBOX_VIRTUAL_PATH_PREFIX=/home/gem/user-data

# —— 可选：外部 OCR ——
# OCR_PP_STRUCTURE_URI=
# OCR_MINERU_URI=
# OCR_MINERU_BACKEND=pipeline
# OCR_TIMEOUT_MS=600000

# —— 可选：浏览器操作 MCP 默认地址 ——
# BROWSER_MCP_URL=http://127.0.0.1:8931/mcp

# —— 可选：Web Push ——
# AI_VAPID_PUBLIC_KEY=
# AI_VAPID_PRIVATE_KEY=
# AI_VAPID_SUBJECT=mailto:admin@wenqu.local

# —— 可选：LibreOffice 不在标准路径时指定 ——
# WENQU_SOFFICE=/usr/bin/soffice

# —— 其它 ——
# SPRINGDOC_ENABLED=false        # Swagger/OpenAPI，生产默认关
# WENQU_DEPLOYMENT_PROFILE=standard   # standard=标准档；enterprise=多租户/SSO/审计全开
# UPLOAD_MAX_FILE_SIZE=256MB
# UPLOAD_MAX_REQUEST_SIZE=260MB
```

```bash
sudo chmod 600 /etc/wenqu/wenqu.env
sudo chown wenqu:wenqu /etc/wenqu/wenqu.env
```

协议行为的配置（检索参数、工具开关、模型供应商与引用、记忆参数等）**不走环境变量**，部署后在系统设置页与「模型供应商」里维护；模型 API Key 经 RSA 加密入库。

### 5.2 手工试跑（先验证再交给 systemd）

```bash
cd /opt/wenqu
sudo -u wenqu env $(grep -v '^#' /etc/wenqu/wenqu.env | xargs) \
  sh -c 'exec java $JAVA_OPTS -jar /opt/wenqu/app/wenqu.jar'
```

> 相对路径按进程工作目录解析，所以工作目录要固定为 `/opt/wenqu`；生产更建议全部使用绝对路径。

### 5.3 systemd 托管

`/etc/systemd/system/wenqu.service`：

```ini
[Unit]
Description=WenQu (问渠) backend
After=network-online.target mysql.service redis-stack-server.service
Wants=network-online.target

[Service]
Type=simple
User=wenqu
Group=wenqu
WorkingDirectory=/opt/wenqu
EnvironmentFile=/etc/wenqu/wenqu.env
ExecStart=/bin/sh -c 'exec /usr/bin/java $JAVA_OPTS -jar /opt/wenqu/app/wenqu.jar'
Restart=always
RestartSec=5
TimeoutStopSec=30
LimitNOFILE=65536

[Install]
WantedBy=multi-user.target
```

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now wenqu
```

> 注意：`AI_JWT_SECRET` 若缺失且在非 `local` profile 下会直接启动失败；这是刻意设计（避免带随机密钥上线）。首次启动会自动在 `AI_SECRETS_DIR` 下生成 `rsa/v1.key`，**请纳入备份，切勿删除**（存量加密凭据靠它解密）。

---

## 6. 配置 Nginx

直接使用仓库的 [`deploy/nginx.conf`](../deploy/nginx.conf)（已处理 `/api/ai/* → /ai/api/ai/*` 映射、SSE 关缓冲、图片/产物/MCP 直通）：

```bash
sudo cp /opt/wenqu/src/deploy/nginx.conf /etc/nginx/sites-available/wenqu
sudo ln -sf /etc/nginx/sites-available/wenqu /etc/nginx/sites-enabled/wenqu
sudo rm -f /etc/nginx/sites-enabled/default
sudo nginx -t && sudo systemctl enable --now nginx && sudo systemctl reload nginx
```

要点：

- 前端 `root` 指向 `/var/www/wenqu`，SPA 路由回退到 `index.html`。
- `/api/` 反代 `http://127.0.0.1:8090/ai/api/`；写成 `/ai/` 会拼成 `/ai/ai/*` 全 404。
- `/api/` 与 `/ai/` 两个 location 均已 `proxy_buffering off`，否则回答不会逐字流式。
- 需要 HTTPS 时在 Nginx 层加证书（certbot 等）；Web Push 与部分浏览器能力要求 HTTPS。

---

## 7. 验证与首次使用

```bash
# 后端健康检查
curl -s http://127.0.0.1:8090/ai/actuator/health     # => {"status":"UP"}

# 服务状态与日志
sudo systemctl status wenqu
sudo journalctl -u wenqu -f
tail -f /opt/wenqu/logs/wenqu.log

# 经 Nginx 验证前端与接口
curl -I http://127.0.0.1/
curl -s http://127.0.0.1/api/ai/...                    # 按实际接口验证反代
```

浏览器打开 `http://<服务器地址>/`：

1. 按引导创建管理员账号（接入 OIDC/SAML 后可改用认证源）。
2. 「智能体 → 模型供应商」登记 OpenAI 兼容网关，按类型登记聊天、向量等模型。
3. 「个人设置 → 默认模型」绑定聊天模型（未绑定时对话会明确提示选择，不会静默兜底）。
4. 「知识库」新建库并绑定向量模型 → 上传文档 → 等待解析完成。
5. 回到对话提问，句末 `[N]` 可查看来源原文。

此时即便**没有装 Meilisearch、没有配任何沙盒/OCR 配置**，以上主链路也应完全可用：关键词召回自动使用 MySQL LIKE，系统巡检里关键词引擎一项显示「mysql LIKE（零依赖），meilisearch 未启用」为正常。

---

## 8. 可选组件：按需启用

### 8.1 Meilisearch（关键词引擎，可选）

不启用时默认 `AI_KEYWORD_ENGINE=mysql`，无需任何配置。

启用步骤：

1. 单独安装 Meilisearch（官方二进制或发行包），只监听 `127.0.0.1:7700` 并设置 master key（≥16 字节，生产需 `production` 模式并要求 key）。
2. 配置三选一：在 `wenqu.env` 设 `AI_KEYWORD_ENGINE=meilisearch`、`AI_MEILI_BASE_URL`、`AI_MEILI_KEY`、`AI_MEILI_INDEX` 后重启；或在设置页「检索设置 → 关键词引擎」切到 `meilisearch` 并填地址与 Key（保存即生效）。
3. 建/重建索引：在设置页触发全量重建，或调 `POST /ai/api/ai/search-index/reindex`（切换引擎保存时也会触发一次全量重建）。索引是 MySQL 的派生数据，丢了不丢语料。
4. 容错行为：Meili 探测失败、鉴权失败或调用失败会自动降级回 MySQL LIKE，不会阻断问答，只影响召回质量；系统巡检与日志会给出降级提示。

### 8.2 沙盒（隔离执行环境，可选）

默认关闭，且**不配置 token 时应用照常启动**（token 校验推迟到首次实际使用；留空即关闭）：

- 不启用时的表现：对话里的命令执行 / `run_code` / 沙盒文件卡 / 工作流「代码执行」节点不可用；文件读写工具回落到宿主会话临时目录；知识库问答、文献检索等不受影响。
- **真沙盒运行依赖 Docker**（provisioner 用 Docker 创建隔离容器），因此纯非 Docker 宿主机上沙盒即为不可用，保持默认关闭即可，无需任何配置。
- 若宿主机另装有 Docker 且确实需要沙盒：按 [`deploy/sandbox-provisioner/`](../deploy/sandbox-provisioner/) 的 `docker-compose.yml` 启动 provisioner，然后在 `wenqu.env` 配置：
  - `SANDBOX_PROVISIONER_URL`（provisioner 地址）
  - `SANDBOX_PROVISIONER_TOKEN`（与 provisioner 侧一致且 ≥32 字符，不足 fail-closed 拒绝启用）
  - `SANDBOX_CALLBACK_BASE_URL`（沙盒容器能访问到的本应用地址，`.../ai` 结尾；缺省时 `run_code` 明确报「回调地址未配」）
  - `SANDBOX_VIRTUAL_PATH_PREFIX`（默认 `/home/gem/user-data`）
  - 重启后在设置页开启 `tool.sandbox.enabled`；`tool.runcode.enabled`（沙盒脚本）默认关，需要再开。
- 另注：`run.sh start` 的 `memory` 后端只提供管理面、没有真实沙盒实例，不适合生产。

### 8.3 OCR（可选）

扫描件识别优先可走知识库绑定的视觉模型；自建版面解析服务时配置 `OCR_PP_STRUCTURE_URI` 或 `OCR_MINERU_URI`（外加 `OCR_MINERU_BACKEND`、`OCR_TIMEOUT_MS`）。部署包在 [`deploy/ocr/`](../deploy/ocr/)。留空不使用。

### 8.4 联网搜索（可选）

- 商业 API（博查 / Tavily）：服务器零安装，在设置页「联网搜索」选服务商、填 Key 并开启。
- 自建 SearXNG：可选方案，部署文件在 [`deploy/searxng/`](../deploy/searxng/)（若不用 Docker，可按其 `settings.yml` 自行以 Python 方式运行）。设置页服务商选 `generic` 并填可达地址。
- 启用还需同时打开平台工具总闸 `tool.enabled` 与智能体能力开关，三层缺一不可；默认关闭。

### 8.5 浏览器操作 MCP（可选）

`BROWSER_MCP_URL` 默认 `http://127.0.0.1:8931/mcp`。不安装时平台级「浏览器操作」显示未连接，助手调用时明确失败，不影响其它能力。需要时可在宿主机以 `npx` 或自备进程提供该 MCP 端点后填入地址。

### 8.6 Web Push（可选）

在部署侧生成 VAPID 密钥对并配置 `AI_VAPID_PUBLIC_KEY` / `AI_VAPID_PRIVATE_KEY` / `AI_VAPID_SUBJECT` 后重启；页面需经 HTTPS（或本机地址）才有资格订阅。留空 = 只发站内通知，不影响主链路。

### 8.7 文档处理转 PDF / 渲染 PNG（可选）

安装 LibreOffice（含 `soffice`）即可；非标准安装位置用 `WENQU_SOFFICE` 指定。未安装时这两类转换明确失败并提示原因。

### 8.8 本机执行器（可选）

工作区文件默认走用户电脑上的执行器，无需服务器额外部署；用户在自己的电脑上运行：

```bash
node scripts/local-agent/wenqu-agent.mjs --server http://<服务器>/ai
```

首次启动打印配对链接与 6 位码，浏览器登录后确认即可。不装执行器不影响知识库问答。

### 8.9 2C2G 精简部署建议

- 跳过 Meilisearch 与沙盒（本来就不装）；
- `JAVA_OPTS=-Xms128m -Xmx512m`，`DB_POOL_MAX=10`，`REDIS_POOL_MAX=16`；
- MySQL 追加 `innodb_buffer_pool_size=192M`、`performance_schema=OFF`；
- 保留 2GB swap；期望内存约 1.4–1.6GB。

---

## 9. 日常运维

### 日志

```bash
tail -f /opt/wenqu/logs/wenqu.log
sudo journalctl -u wenqu -f
```

### 升级

```bash
# 1. 先备份（见下节）
cd /opt/wenqu/src && git pull
# 2. 后端
mvn -s deploy/maven-settings.xml clean package -DskipTests
sudo cp target/wenqu.jar /opt/wenqu/app/wenqu.jar
sudo systemctl restart wenqu
# 3. 前端（web/ 有改动时）
cd web && npm ci && npm run build && sudo cp -r dist/* /var/www/wenqu/
# 4. Nginx 配置有改动时
sudo cp deploy/nginx.conf /etc/nginx/sites-available/wenqu && sudo nginx -t && sudo systemctl reload nginx
```

### 备份与恢复

**必须备份三样**：数据库、业务数据目录（含 RSA 密钥）、用户自装技能；建议同时归档事件日志目录。

```bash
# 数据库
mysqldump -h127.0.0.1 -u wenqu -p --single-transaction --databases wenqu_ai | gzip > /backup/wenqu-db-$(date +%F).sql.gz
# 业务数据 + RSA 密钥环 + 技能 + 记忆（一个都不能少）
tar czf /backup/wenqu-data-$(date +%F).tar.gz -C /opt/wenqu data user-data
# 会话事件日志（默认在运行用户家目录，见第 5 节与「部署与运维」手册）
tar czf /backup/wenqu-journal-$(date +%F).tar.gz -C /home/wenqu .wenqu/agent-journal
# 配置
cp /etc/wenqu/wenqu.env /backup/wenqu.env.bak

# 恢复
gunzip -c /backup/wenqu-db-<日期>.sql.gz | mysql -h127.0.0.1 -u root -p
tar xzf /backup/wenqu-data-<日期>.tar.gz -C /opt/wenqu
sudo chown -R wenqu:wenqu /opt/wenqu/data /opt/wenqu/user-data
sudo systemctl restart wenqu
```

### 禁止事项

| 禁止 | 原因 |
| --- | --- |
| 把 `/etc/wenqu/wenqu.env` 提交进 git | 密钥泄露 |
| 删除或覆盖 `AI_SECRETS_DIR` 下已用过的 `rsa/vN.key` | 存量加密凭据（模型 Key、凭据等）永久解不开，且不可逆 |
| 公网放行 8090 / 3306 / 6379 / 7700 | 绕过 Nginx 暴露管理面与中间件 |
| 未设 `SERVER_ADDRESS=127.0.0.1` 且放行 8090 | 后端绕过 Nginx 直连 |

---

## 10. 常见问题

| 现象 | 原因与处置 |
| --- | --- |
| 启动报 Redis 连接失败 / 模块缺失 | 装的是普通 `redis-server` 而非 Redis Stack；确认 `MODULE LIST` 有 `search`，且 `REDIS_HOST/PORT/PASSWORD` 正确 |
| 启动报缺 `DB_PASSWORD` / 连库失败 | 库需预先创建 `wenqu_ai`（utf8mb4）；`DB_PASSWORD` 必须提供，缺失 fail-fast |
| 生产登录随机 401、重启全员掉线 | 未设 `SPRING_PROFILES_ACTIVE=prod` 或 `AI_JWT_SECRET` 缺失，走了 local 临时随机密钥 |
| 页面能打开但接口全部 404 | Nginx 未用仓库版配置，`/api/` 必须替换成 `/ai/api/` |
| 回答不逐字流式、一次全出来 | 反代缺 `proxy_buffering off`，使用仓库版 `deploy/nginx.conf` |
| 前端构建失败，报 `ERR_INVALID_ARG_TYPE` 或堆溢出 | Node 版本过低（需 ≥22.12 或 20.19+）；或设 `WENQU_BUILD_HEAP_MB=6144` |
| 沙盒/`run_code` 报未配置或超时 | 可选能力未启用；确认 `SANDBOX_PROVISIONER_TOKEN`（≥32 字符）、provisioner 可达、`SANDBOX_CALLBACK_BASE_URL` 从沙盒视角可达 |
| 系统巡检关键词引擎显示「mysql LIKE」 | 正常状态（未启用 Meilisearch）；启用后若显示降级，检查 Meili 可达性与 Key 一致性 |
| 扫描件解析失败 | 未配 OCR 且对应知识库未绑定视觉模型；两者选其一 |
| 转 PDF / 渲染 PNG 报未找到 soffice | 安装 LibreOffice 或设置 `WENQU_SOFFICE` |

---

## 11. 待按实际环境确认

- 是否需要绑定域名与 HTTPS（Web Push、安全连接场景需要）。
- MySQL / Redis 是部署在本机还是外部实例（外部则调整 `DB_HOST` / `REDIS_HOST` 并做好网络与认证）。
- 是否启用 Meilisearch：知识库规模大或需要中文分词相关度时建议启用，小规模可保持 MySQL LIKE。
- 是否需要沙盒：若宿主机不装 Docker，保持关闭即可，不影响问答主链路。

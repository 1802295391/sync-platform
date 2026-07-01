# sync-platform 开发环境启动指南
#录制回放演示视频
https://github.com/user-attachments/assets/cff56ae1-2460-4e00-8e43-d7ca84139281
## 项目结构

```
sync-platform/
├── sync-common/     # 公共协议类（AgentMessage、ActionMessage 等）
├── sync-gateway/    # Netty WebSocket 网关（被 sync-api 依赖，不独立运行）
├── sync-core/       # JPA 实体 + Service（被 sync-api 依赖，不独立运行）
├── sync-api/        # Spring Boot 主服务  port 8080（HTTP）+ 9090（Netty WS）
└── sync-frontend/   # Vue3 前端  port 5173
```

外部依赖（Docker）：
- MySQL 8.0    → localhost:3307  db=sync_platform  user=root  pwd=sync123
- Redis 7.2    → localhost:6379
- RabbitMQ     → localhost:5672  管理页: http://localhost:15672

Sonic Agent（独立 jar）：
- 路径：`~/sonic/sonic-agent-macosx-arm64.jar`
- 配置：`~/sonic/config/application-sonic-agent.yml`
- 连接后端网关：`ws://127.0.0.1:9090/server/websockets/agent/local-agent-001`

---

## 一、启动 Docker 基础服务

```bash
# 首次或重启后启动（已存在则跳过 docker run，直接 start）
docker start sync-mysql sync-redis sync-rabbitmq

# 验证
docker ps
```

---

## 二、构建后端（代码有改动时执行）

```bash
cd ~/sync-platform
mvn install -pl sync-common,sync-gateway,sync-core,sync-api -am -q
```

---

## 三、启动 sync-api（后端主服务）

```bash
# 后台运行，日志写入 /tmp/sync-api.log
nohup mvn -f ~/sync-platform/sync-api/pom.xml spring-boot:run \
  > /tmp/sync-api.log 2>&1 &

# 验证启动
tail -f /tmp/sync-api.log | grep -E "Started|gateway started|ERROR"
# 期望看到：
#   Netty gateway started on port 9090
#   Started SyncApiApplication in ...
```

停止：
```bash
kill $(lsof -ti:8080)
```

---

## 四、启动 Sonic Agent（设备桥接）

```bash
cd ~/sonic
nohup java -Dfile.encoding=utf-8 -jar sonic-agent-macosx-arm64.jar \
  > /tmp/sonic-agent.log 2>&1 &

# 验证连接（约 10s 后）
tail -f ~/sonic/logs/sonic-agent.log | grep -E "auth|Connected|heartBeat"
# 期望看到：
#   Connected and auth...
#   server auth successful!
#   Agent <- Server message: {"msg":"heartBeat"}
```

停止：
```bash
kill $(pgrep -f sonic-agent)
```

---

## 五、启动 OCR 服务

```bash
cd ~/sync-platform/sync-ocr

# 首次安装依赖（约 2~3 分钟）
pip install -r requirements.txt

# 启动（首次启动约 40s：easyocr 加载中文模型）
nohup bash start.sh > /tmp/sync-ocr.log 2>&1 &

# 验证（等待 Uvicorn running 日志出现）
sleep 45 && grep -q "Uvicorn running" /tmp/sync-ocr.log && echo "OK"
# 期望输出：OK

# 冒烟测试
curl -s -X POST http://localhost:8000/ocr/click_by_text \
  -H "Content-Type: application/json" \
  -d '{"image":"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwADhQGAWjR9awAAAABJRU5ErkJggg==","text":"x","hint_x":0.5,"hint_y":0.5}' | python3 -c "import sys,json; r=json.load(sys.stdin); print('OK' if not r['found'] else r)"
# 期望输出：OK
```

停止：
```bash
kill $(lsof -ti:8000)
```

---

## 六、启动前端

```bash
cd ~/sync-platform/sync-frontend
npm run dev > /tmp/sync-frontend.log 2>&1 &

# 访问：http://localhost:5173
```

---

## 六、Android 设备接入

1. 手机开启 USB 调试，用数据线连接 Mac
2. 手机屏幕点击"允许 USB 调试"弹窗
3. 验证：
   ```bash
   adb devices
   # 期望：ARMR024115007923    device
   ```
4. 如果显示 `unauthorized`，重启 ADB：
   ```bash
   adb kill-server && adb start-server
   ```
5. 设备会在数据库中自动注册（约 5s）：
   ```bash
   docker exec sync-mysql bash -c \
     "MYSQL_PWD=sync123 mysql -u root sync_platform -se 'SELECT udid,model,status FROM devices;'"
   ```

---

## 七、快速验证全链路

```bash
# 1. 检查所有服务
docker ps                          # MySQL/Redis/RabbitMQ 都 Up
lsof -i:8080 | grep LISTEN         # sync-api HTTP
lsof -i:9090 | grep LISTEN         # sync-api Netty WS gateway
pgrep -fl sonic-agent              # Sonic Agent

# 2. 检查 Agent 连接状态
grep "heartBeat" ~/sonic/logs/sonic-agent.log | tail -1

# 3. 检查设备状态
docker exec sync-mysql bash -c \
  "MYSQL_PWD=sync123 mysql -u root sync_platform -se \
   'SELECT udid,model,brand,resolution_w,resolution_h,status FROM devices;'"
```

---

## 关键配置文件

| 文件 | 说明 |
|------|------|
| `sync-api/src/main/resources/application.yml` | 数据库/Redis/RabbitMQ 连接 |
| `~/sonic/config/application-sonic-agent.yml` | Agent 指向后端地址和 key |

### `~/sonic/config/application-sonic-agent.yml` 内容：
```yaml
sonic:
  agent:
    host: 10.30.190.203   # 本机局域网 IP（用 ifconfig 确认）
    port: 7777
    key: local-agent-001  # 必须与 agents 表中的 agent_id 一致
  server:
    host: 127.0.0.1
    port: 9090
```

### agents 表记录（已存在，无需重建）：
```
id=1  agent_id=local-agent-001  host=127.0.0.1  port=7777
```

---

## 常见问题

**Q: sync-api 启动失败，日志显示 DB 连接错误**
```bash
docker start sync-mysql && sleep 3
# 再重启 sync-api
```

**Q: Sonic Agent 无法连接网关（Connection refused）**
- 检查 sync-api 是否启动：`lsof -i:9090 | grep LISTEN`
- 检查配置：`~/sonic/config/application-sonic-agent.yml` 中 `server.host/port` 是否正确

**Q: 设备显示 unauthorized**
```bash
adb kill-server && adb start-server
# 然后在手机上点击"允许 USB 调试"
```

**Q: 本机 IP 变了，Agent 注册失败**
```bash
# 查本机 IP
ipconfig getifaddr en0
# 修改配置
vi ~/sonic/config/application-sonic-agent.yml  # 更新 sonic.agent.host
```





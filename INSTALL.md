# 安装与依赖清单

sync-platform 是手机自动化录制/回放平台,由四个 Java 后端模块(sync-common / sync-gateway / sync-core / sync-api)、Vue3 前端(sync-frontend)和 Python OCR 服务(sync-ocr)组成。

## 1. 运行时 / 工具链(需手动预装)

| 组件 | 版本要求 | 说明 |
|---|---|---|
| JDK | 17+(`java.version=17`) | 构建运行后端 |
| Maven | 3.9+ | 后端多模块构建 |
| Node.js | 20.19+ / 22.12+ | Vite 8 要求 |
| npm | 10+ | 前端依赖管理 |
| Python | 3.9+ | OCR 服务 |
| Android platform-tools(adb) | 1.0.41+ | 通过 `adb.path` 配置路径 |
| Docker / Docker Compose | — | 起 MySQL / Redis / RabbitMQ |

## 2. 基础设施(一键启动)

```bash
docker-compose up -d
```

- **MySQL 8.0** — 宿主端口 `3307`→3306,库 `sync_platform`,账号 `root/sync123`(首次启动自动执行 `sync-api/src/main/resources/schema.sql`)
- **Redis 7.2** — `6379`
- **RabbitMQ 3.13-management** — `5672`(管理台 `15672`),账号 `sync/sync123`

## 3. 后端(Java / Maven)

依赖由 Spring Boot 3.2.5 BOM 统一管理,`mvn` 会自动拉取:

- Spring Boot starters:`web`、`websocket`、`data-jpa`、`data-redis`、`starter`
- `spring-rabbit`(AMQP)、`spring-web`
- `io.netty:netty-all:4.1.111.Final`
- `com.mysql:mysql-connector-j`(runtime)
- `jackson-databind`、`lombok`(注解处理器)、`spring-boot-starter-test`(test)

构建与启动:

```bash
# 先把被依赖模块装进本地 .m2
mvn -pl sync-common,sync-gateway,sync-core install -DskipTests
# 启动 API(内含 Netty 网关,端口 8080 / 9090)
mvn -pl sync-api spring-boot:run
```

可用环境变量覆盖配置:`DB_HOST` `DB_PORT` `DB_USERNAME` `DB_PASSWORD`、`REDIS_HOST` `REDIS_PORT`、`RABBITMQ_HOST` `RABBITMQ_PORT` `RABBITMQ_USERNAME` `RABBITMQ_PASSWORD`、`OCR_SERVICE_URL`、`ADB_PATH`。

## 4. 前端(Vue3 / Vite)

```bash
cd sync-frontend
npm install
npm run dev      # 开发服务器 https://localhost:5173
npm run build    # 生产构建(含 vue-tsc 类型检查)
```

- 生产依赖:`vue ^3.5.34`、`vue-router ^4.6.4`、`pinia ^3.0.4`、`element-plus ^2.14.0`、`axios ^1.16.1`
- 开发依赖:`vite ^8`、`@vitejs/plugin-vue`、`typescript ~6.0`、`vue-tsc`、`vitest`、`@vue/test-utils`、`@pinia/testing`、`jsdom`、`@types/node`、`@vue/tsconfig`

## 5. OCR 服务(Python / FastAPI)

```bash
cd sync-ocr
pip install -r requirements.txt
./start.sh       # 默认 http://localhost:8000
```

依赖:`paddlepaddle>=3.2.1`、`paddleocr>=3.6.0`、`fastapi==0.115.0`、`uvicorn[standard]==0.30.0`、`numpy<2.0`、`pytest==8.3.2`

## 6. 启动顺序

1. `docker-compose up -d`(MySQL / Redis / RabbitMQ)
2. `cd sync-ocr && ./start.sh`(OCR,端口 8000)
3. 后端:install 依赖模块后 `mvn -pl sync-api spring-boot:run`(端口 8080 / 网关 9090)
4. 前端:`cd sync-frontend && npm run dev`(端口 5173)
5. 用 USB/WiFi 连接 Android 设备,确认 `adb devices` 可见

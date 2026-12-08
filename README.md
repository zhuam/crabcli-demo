# 图书馆管理系统（library-server）

基于 Spring Boot 的图书管理系统。后端 API 与静态前端页面由同一个进程提供，数据存储在单文件 SQLite 数据库中。

## 快速开始

前置依赖：

- JDK 17 或更高版本（`library-server/pom.xml` 中 `java.version` 为 `17`，Spring Boot 3.5.4 要求 JDK 17+）
- Maven 3.9+
- OpenSSL（快速开始第三条命令与「JWT_SECRET」节用 `openssl rand` 生成密钥；若环境未安装，可改用下文的 `head -c 48 /dev/urandom | base64`）

在仓库根目录依次执行以下三条命令：

```bash
cd library-server
mvn -q package
JWT_SECRET=$(openssl rand -base64 48) java -jar target/library-server-0.1.0-SNAPSHOT.jar
```

> 若环境未安装 `openssl`，第三条命令会把密钥生成为空串，应用启动失败并提示 `JWT_SECRET` 未设置。此时可改用 `JWT_SECRET=$(head -c 48 /dev/urandom | base64) java -jar target/library-server-0.1.0-SNAPSHOT.jar`，详见「JWT_SECRET」节。

启动后访问：

- 前端入口：http://localhost:8080/login.html
- 健康检查：http://localhost:8080/api/health ，返回 `{"status":"UP"}`

种子账号（来自 `src/main/resources/data.sql`，仅用于本地联调）：

| 用户名 | 密码 | 角色 |
| --- | --- | --- |
| `admin` | `admin123` | 系统管理员 |
| `librarian` | `lib123456` | 馆员 |
| `reader01` | `reader123` | 读者（张小明） |

## 配置

配置来源为 `library-server/src/main/resources/application.yml`，可用同名环境变量覆盖。

### JWT_SECRET（必填）

`application.yml` 中写作 `library.jwt.secret: ${JWT_SECRET:}`，没有默认密钥。`JwtService` 在构造函数中校验：

- 未设置或为空白时，启动失败；
- 长度不足 32 字节时，启动失败（HS256 要求至少 256 位密钥）。

生成并导出密钥（OpenSSL）：

```bash
export JWT_SECRET=$(openssl rand -base64 48)
```

环境未安装 OpenSSL 时，可用系统自带的 `head` 与 `base64`（Linux/macOS）生成同等强度的密钥：

```bash
export JWT_SECRET=$(head -c 48 /dev/urandom | base64)
```

`JWT_SECRET` 只影响登录令牌的签发与校验。修改它会使已签发的令牌全部失效，需要重新登录。

### 其它配置项

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `server.port` | `8080` | HTTP 监听端口 |
| `library.jwt.ttl-seconds` | `7200` | 登录令牌有效期（秒），可用环境变量 `JWT_TTL_SECONDS` 覆盖 |
| `spring.datasource.url` | `jdbc:sqlite:data/library.db?journal_mode=WAL` | SQLite 数据库文件路径，相对于启动时的工作目录 |

### 数据库

- 数据库文件为 `data/library.db`。按上面的启动方式，工作目录是 `library-server`，文件位于 `library-server/data/library.db`。
- 每次启动时按 `src/main/resources/schema.sql` 建表、按 `src/main/resources/data.sql` 写入种子数据。脚本使用 `IF NOT EXISTS` / `OR IGNORE`，重复启动幂等。
- 数据库文件已被 `.gitignore` 的 `data/` 规则忽略，不会提交到版本库。需要重置数据时，停止服务后删除 `library-server/data/` 目录，再重新启动。

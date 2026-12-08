# 图书馆管理系统（library-server）

基于 Spring Boot 的图书管理系统。后端 API 与静态前端页面由同一个进程提供，数据存储在单文件 SQLite 数据库中。

## 快速开始

前置依赖：

- JDK 17 或更高版本（`library-server/pom.xml` 中 `java.version` 为 `17`，Spring Boot 3.5.4 要求 JDK 17+）
- Maven 3.9+
- `openssl`（生成 `JWT_SECRET`；缺失时可用下文 `/dev/urandom` 兜底。Windows 写法见下一节）

在仓库根目录依次执行以下命令（Linux / macOS，bash 或 zsh）：

```bash
cd library-server
mvn -q package

# 生成 JWT_SECRET：优先 openssl；缺失时退回 /dev/urandom；仍为空则直接报错退出
if command -v openssl >/dev/null 2>&1; then
  export JWT_SECRET=$(openssl rand -base64 48)
else
  echo "警告：未找到 openssl，改用 /dev/urandom 生成 JWT_SECRET。" >&2
  export JWT_SECRET=$(LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | head -c 48)
fi
[ -n "$JWT_SECRET" ] || { echo "错误：JWT_SECRET 生成失败：openssl 与 /dev/urandom 均不可用。请手动指定至少 32 字节的随机密钥，例如 export JWT_SECRET='你的随机密钥'。" >&2; exit 1; }

java -jar target/library-server-0.1.0-SNAPSHOT.jar
```

Windows（PowerShell，无需安装 `openssl`）：

```powershell
cd library-server
mvn -q package

# 用 .NET 加密随机数生成 48 字节密钥
$bytes = New-Object byte[] 48
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$rng.GetBytes($bytes)
$rng.Dispose()
$env:JWT_SECRET = [Convert]::ToBase64String($bytes)

java -jar target/library-server-0.1.0-SNAPSHOT.jar
```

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

生成并导出密钥：

```bash
# 无 openssl 时的兜底生成、以及 Windows 写法，见上方「快速开始」
export JWT_SECRET=$(openssl rand -base64 48)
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
- 每次启动都会执行 `src/main/resources/schema.sql` 建表、`src/main/resources/data.sql` 写入种子数据（`application.yml` 中 `spring.sql.init.mode: always`）。脚本使用 `IF NOT EXISTS` / `OR IGNORE`，重复启动幂等。
- 数据库文件已被 `.gitignore` 的 `data/` 规则忽略，不会提交到版本库。需要重置数据时，停止服务后删除 `library-server/data/` 目录，再重新启动。

## 排障

- 启动报 `IllegalStateException: 环境变量 JWT_SECRET 未设置`：密钥没有成功生成。先确认 `openssl` 可用，或按「快速开始」用 `/dev/urandom` / PowerShell 兜底生成；服务端不会使用默认密钥。
- 启动报 `SQLITE_IOERR_FSYNC` 或 `disk I/O error`：SQLite 无法在部分 FUSE / NFS 挂载的工作目录上完成 fsync。把项目（或至少 `library-server/data/`）放到本地磁盘目录后再启动。

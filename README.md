# A股异动计算器 · Android 本地版

一个**纯本地计算**的 A 股「异动计算器」Android App：输入股票代码或名称，基于个股与对应板块指数的日线与实时行情，计算**异动触发位、安全垫、涨停挂价**等指标，输出等宽文本报告。

> 适用于尾盘「压异动」场景下的挂单价格测算。计算结果仅供参考，不构成投资建议。

<p align="center">
  <img src="docs/screenshots/overview.jpg" width="260" alt="主界面与结构化报告：窗口余量、今日/明日触线与安全价"/>
  <img src="docs/screenshots/strategy.jpg" width="260" alt="尾盘策略与连板测算摘要"/>
  <img src="docs/screenshots/detail.jpg" width="260" alt="完整计算明细：最敏感起算日、滚动触线、绑定诊断"/>
</p>

## 下载安装

到 [Releases](../../releases) 页面下载最新的 `yidong-calculator-*.apk`，在手机上允许「安装未知来源应用」后安装。

安装前建议核对 SHA-256（每个 Release 的说明里都会给出）：

```powershell
Get-FileHash .\yidong-calculator-*.apk -Algorithm SHA256
```

- 包名 `com.yidong.calc`，最低 Android 8.0（API 26）
- 下载后可核对 SHA-256 与签名指纹，见下方「校验」

## 特性

- **完全本地计算**：纯 Kotlin 引擎，不依赖任何云端函数 / 服务器，APK 内不含任何 token 或密钥
- **双行情源自动降级**：实时行情腾讯优先、新浪兜底；历史日线腾讯双入口（`newfqkline` / `fqkline`）互为备份
- **盘中/收盘智能取数**：09:15–15:30 评估当日（优先实时，收盘后优先完整日线）；15:31 起及盘前/休市日自动切至下一交易日（以最近收盘价与指数作为基准，未更新日线时可用实时收盘补齐）
- **内置交易日历**（2022-01-01 至 2027-12-31）：越界明确拒绝计算，不猜测周末/节假日
- **前复权处理**：个股用前复权 `qfqday`，指数用不复权 `day`；盘中 K 线与已完成日线严格隔离
- **脏数据拒绝**：行情解析器对异常数据直接拒绝并降级，不会静默产出错误结果
- **完备的测试**：单元测试 + Python 对齐 Golden Test + 回归套件 + 真实行情冒烟（可选）

## 计算口径

本工具将**分红、送股、转增**等除权因素纳入计算，并对历史价格做一致性处理，避免出现部分交易软件因复权口径错误导致的异动价格偏差。

## 校验

每个 Release 都会附上安装包的 SHA-256 与签名证书指纹。v1.2 安装包的校验信息：

```
SHA-256        : 20c1ef7b7b39cbb9f132f410de1eba8e443e02fd7d9acfb0b0c81267ae455fdd
证书 DN        : CN=Yidong Calculator, OU=Release, O=Yidong, L=NA, ST=NA, C=CN
证书指纹       : 6F:5A:F0:BC:96:C8:1E:C4:1A:CB:80:51:45:6A:49:E8:
                 30:9C:1E:33:7D:01:E1:90:39:85:03:8B:AE:4B:D6:2F
```

自行核对：

```powershell
Get-FileHash .\yidong-calculator-*.apk -Algorithm SHA256

& "$env:LOCALAPPDATA\Android\Sdk\build-tools\34.0.0\apksigner.bat" verify --print-certs .\yidong-calculator-*.apk
```

> 指纹与上表不符的安装包并非本项目发布，请勿安装。

## 权限与隐私

- 仅申请 `INTERNET` 一项权限，只用于获取行情数据
- 不需要账号，不收集、不上传任何个人信息或使用记录
- 查询历史仅保存在本机应用私有目录，不同步、不备份到云端
- 全部计算在手机本地完成，没有自建服务器参与

## 构建

要求：JDK 17、Android SDK Platform 34、Build Tools 34.0.0。

在本目录创建不入库的 `local.properties`：

```properties
sdk.dir=C\:\\Users\\<用户名>\\AppData\\Local\\Android\\Sdk
```

Debug 包（本地调试用）：

```powershell
.\gradlew.bat assembleDebug
```

Release 包需要先准备仓库外的签名材料。在仓库根目录创建 `keystore.properties`（已在 `.gitignore` 中，不会入库）：

```properties
storeFile=../yidong-signing/release.keystore
storePassword=<你的密码>
keyAlias=yidong
keyPassword=<你的密码>
```

也可以用环境变量 `YIDONG_STORE_FILE` / `YIDONG_STORE_PASSWORD` / `YIDONG_KEY_ALIAS` / `YIDONG_KEY_PASSWORD` 代替。缺少签名材料时 `assembleRelease` 会构建出未签名包。

```powershell
.\gradlew.bat assembleRelease
```

产物：`app\build\outputs\apk\release\app-release.apk`。

> **务必单独备份 keystore 与密码**。丢失后无法再用同一签名发布更新，老用户将无法覆盖安装。

## 验证

```powershell
.\gradlew.bat lintDebug
.\tools\test_android.ps1
.\tools\test_android.ps1 -Assemble
```

测试脚本会临时映射一个 ASCII 盘符来运行 Gradle，因为 Gradle Test Worker 在部分 Windows 环境中无法从含中文的项目路径启动；脚本结束后会移除映射。

真实行情冒烟默认跳过；显式启用：

```powershell
$env:YIDONG_LIVE_TEST = '1'
.\tools\test_android.ps1 -LiveOnly
```

## 交易日历更新

当前 APK 资产覆盖到 2027-12-31，越界会明确拒绝计算，不会猜测周末或节假日。更新时只在构建机临时提供 Tushare token：

```powershell
$env:TUSHARE_TOKEN = '<仅当前进程使用>'
python .\tools\generate_trade_calendar.py
```

token 不会写入 JSON 或 APK。每次更新后重跑测试、lint 和 APK 构建。

## 项目结构

```text
app/src/main/java/com/yidong/calc/
├── engine/    # 纯 Kotlin 计算核心（无 Android / 网络依赖）
├── data/      # 行情数据源（腾讯/新浪）、HTTP 传输、交易日历
└── ui/        # Activity、报告渲染、结构化视图
app/src/test/  # 单元测试、Python 对齐 Golden Test、回归套件
tools/         # 测试脚本、交易日历生成脚本
```

## 已知边界

- 腾讯和新浪均为非正式公共行情接口，协议可能变化；解析器采取脏数据拒绝和来源降级策略
- 首版尚未提供历史日线的第二供应商；腾讯两个历史入口都失败时会明确报错
- 没有网络时不会伪造「实时」；当前版本也未做持久化行情缓存

## 免责声明

- 本项目仅供**个人学习与技术交流**使用，不构成任何投资建议。
- 行情数据来自腾讯、新浪的**非正式公开接口**，仅供个人使用；如有商用需求，请自行向数据提供方获取授权。
- 作者不对因使用本软件产生的任何投资损失、数据错误或服务中断承担责任。

## License

[MIT](LICENSE)

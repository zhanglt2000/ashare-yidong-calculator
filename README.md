# 异动计算器（Android 本地版）

一个**纯本地计算**的 A 股「异动计算器」Android App：输入股票代码，基于个股与对应板块指数的日线与实时行情，计算异动触发位、安全垫、涨停挂价等指标，输出等宽文本报告。

> 本仓库是 Python 版 `yidong_calc_core` 的 Kotlin/Android 移植，内置共享计算核心的 Golden Test 保证与 Python 版结果一致。

<p align="center">
  <img src="docs/screenshots/overview.jpg" width="260" alt="主界面与结构化报告：窗口余量、今日/明日触线与安全价"/>
  <img src="docs/screenshots/strategy.jpg" width="260" alt="尾盘策略与连板测算摘要"/>
  <img src="docs/screenshots/detail.jpg" width="260" alt="完整计算明细：最敏感起算日、滚动触线、绑定诊断"/>
</p>

## 特性

- **完全本地计算**：纯 Kotlin 引擎，不依赖任何云端函数 / 服务器，APK 内不含任何 token 或密钥
- **双行情源自动降级**：实时行情腾讯优先、新浪兜底；历史日线腾讯双入口（`newfqkline` / `fqkline`）互为备份
- **盘中/收盘智能取数**：交易日前 09:15 用上一交易日；09:15–15:30 优先实时；收盘后优先完整日线，未更新时可用实时收盘回退
- **内置交易日历**（2022-01-01 至 2027-12-31）：越界明确拒绝计算，不猜测周末/节假日
- **前复权处理**：个股用前复权 `qfqday`，指数用不复权 `day`；盘中 K 线与已完成日线严格隔离
- **脏数据拒绝**：行情解析器对异常数据直接拒绝并降级，不会静默产出错误结果
- **完备的测试**：单元测试 + Python 对齐 Golden Test + 回归套件 + 真实行情冒烟（可选）

## 运行链路

```text
手机 UI
  ├─ 腾讯实时行情（首选）→ 新浪实时行情（缺项备用）
  ├─ 腾讯 newfqkline（首选）→ fqkline（协议备用）
  ├─ APK 内置交易日历（2022-01-01 至 2027-12-31）
  └─ 纯 Kotlin YidongEngine → 等宽文本报告
```

## 构建

要求：JDK 17、Android SDK Platform 34、Build Tools 34.0.0。

在本目录创建不入库的 `local.properties`：

```properties
sdk.dir=C\:\\Users\\<用户名>\\AppData\\Local\\Android\\Sdk
```

然后执行：

```powershell
.\gradlew.bat assembleDebug
```

产物：`app\build\outputs\apk\debug\app-debug.apk`。

安装到已开启 USB 调试的手机：

```powershell
adb install -r .\app\build\outputs\apk\debug\app-debug.apk
```

## 验证

```powershell
.\gradlew.bat lintDebug
.\tools\test_android.ps1
.\tools\test_android.ps1 -Assemble
```

测试脚本会直接复用项目内 `.gradle-user-home` 缓存；`-Assemble` 会在单元测试通过后同时生成 Debug APK。

真实行情冒烟默认跳过；显式启用：

```powershell
$env:YIDONG_LIVE_TEST = '1'
.\tools\test_android.ps1 -LiveOnly
```

> 注：`test_android.ps1` 会临时用 ASCII 盘符运行测试，因为 Gradle Test Worker 在部分 Windows 环境中无法从含中文的项目路径启动；脚本结束后会移除映射。

## 交易日历更新

当前 APK 资产覆盖到 2027-12-31，越界会明确拒绝计算，不会猜测周末或节假日。更新时只在构建机临时提供 Tushare token：

```powershell
$env:TUSHARE_TOKEN = '<仅当前进程使用>'
python .\tools\generate_trade_calendar.py
```

token 不会写入 JSON 或 APK。每次更新后重跑测试、lint 和 APK 构建。

## 项目结构

```text
app/src/main/java/com/zhanglt2000/yidong/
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
- Debug APK 使用 Android 调试证书，仅用于侧载验证；正式发布需配置独立 release 签名

## 免责声明

- 本项目仅供**个人学习与技术交流**使用，不构成任何投资建议。
- 行情数据来自腾讯、新浪的**非正式公开接口**，仅供个人使用；如有商用需求，请自行向数据提供方获取授权。
- 作者不对因使用本软件产生的任何投资损失、数据错误或服务中断承担责任。

## License

[MIT](LICENSE)

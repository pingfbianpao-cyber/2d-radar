# 2D 雷达（蓝牙雷达 App）

STM32 激光测距扫描雷达的安卓配套 App：舵机带动激光测距模块做 0–180° 扫描，数据经蓝牙串口（SPP）发到手机，App 把（角度，距离）画成 2D 雷达图，并保留分级蜂鸣报警控制。

安装包在 [Releases](https://github.com/pingfbianpao-cyber/2d-radar/releases) 里下载 APK 即可（允许未知来源）。Release 包是固定签名，每个新版本都能直接覆盖升级，不用卸载重装。

<img src="docs/screenshot-radar.jpg" width="360" alt="雷达页截图：0–180° 扫描图、量程切换与控制面板">

## 硬件

- 主控：STM32F103C8T6
- 舵机：0–180°，带动激光测距模块扫描
- 激光测距模块 + 蜂鸣器（按距离分级报警）
- 蓝牙模块：DX-BT04（SPP），USART3 9600 8N1

## App 功能

原生 Kotlin，无第三方 UI 库，三个页面：

- **雷达页**：2D 雷达扫描图（余晖轨迹、报警圈），量程 7 档分两行（60/100/200/400cm + 10/20/40m，米档圈层标注为米制），模式切换（雷达/手动）、报警开关、手动角度滑杆
- **串口助手页**：文本和十六进制都能发（hex 支持 `41 42`、`4142`、`0x41,0x42`，格式不对拒绝发送），无换行的二进制帧也能及时显示；日志记录实际收发的字节，带暂停、收发字节计数、发送历史、定时循环发送、日志过滤、换行方式四选（无/`\r\n`/`\n`/`\r`），可编辑快捷指令，日志可保存分享。调试别的蓝牙串口设备也能用
- **连接页**：列出手机已配对的蓝牙设备点选连接（需先在系统蓝牙里配对），断线自动重连（间隔递增、最多 20 次），手动断开不会自己连回来

## 通信协议

设备 → 手机，每 100ms 一帧（ASCII，`\r\n` 结尾）：

```
ANG:<角度度>,DIST:<距离cm,4位小数>,LEVEL:<危险等级>
```

距离超时时 `DIST=40.0000,LEVEL=ERR`（假值，App 不画点）。LEVEL 取值：`SAFE` / `CAUTION` / `WARNING` / `DANGER` / `HIGH DANGER` / `SERVER` / `CRITICAL` / `BLIND` / `ERR`（注意 `HIGH DANGER` 带空格，解析按行尾整段取）。

手机 → 设备指令（`\r\n` 结尾）：

| 指令 | 作用 |
| --- | --- |
| `MODE:RADAR`（别名 `RADAR_ON`） | 雷达扫视模式 |
| `MODE:MANUAL`（别名 `RADAR_OFF`） | 手动模式，停在当前角度 |
| `ANG:90` | 目标角度 0–180，平滑跟随，自动切手动模式 |
| `ALM_ON` | 开报警 |
| `ALM_OFF` | 关报警并立即关蜂鸣器 |

## 构建与发版

发版走 GitHub Actions：推代码到 main 自动构建验证，打版本标签（如 `v1.3.1`）自动构建并把 APK 挂到 Release，永久保留。签名用固定 keystore（存在仓库 Secrets 里），所以 Release 包之间可以覆盖升级。

本地构建环境：JDK 17、Android SDK（platform 34、build-tools 34.0.0），minSdk 26 / targetSdk 34，AGP 8.5.2，Kotlin 1.9.24，Gradle 8.7。

```bash
cd android-app
./gradlew assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`。注意本地 debug 包签名与 Release 包不同，覆盖不了已装的 Release 版，要装先卸载；日常使用直接下 Release 包即可。

注：仓库未包含 `gradle/wrapper/gradle-wrapper.jar`（二进制文件）。本地装有 Gradle 时在 `android-app` 目录跑一次 `gradle wrapper --gradle-version 8.7` 即可生成；或用 Android Studio 打开工程会自动补齐。

## 注意事项

- 扫描速度是物理上限：单次测距约 20–30ms，180° 逐度采样一帧要数秒，不是实时雷达。
- 舵机启动电流尖峰会拉低电压，扫着扫着蓝牙断开多半是供电问题：舵机单独供电或加大电容。
- 激光头光心尽量贴着舵机转轴装，否则图的原点会偏。

## 许可证

MIT，见 [LICENSE](LICENSE)。

# 2D 雷达（蓝牙雷达 App）

STM32 激光测距扫描雷达的安卓配套 App：舵机带动激光测距模块做 0–180° 扫描，数据经蓝牙串口（SPP）发到手机，App 把（角度，距离）画成 2D 雷达图，并保留分级蜂鸣报警控制。

<img src="docs/screenshot-radar.jpg" width="360" alt="雷达页截图：0–180° 扫描图、量程切换与控制面板">

## 硬件

- 主控：STM32F103C8T6
- 舵机：0–180°，带动激光测距模块扫描
- 激光测距模块 + 蜂鸣器（按距离分级报警）
- 蓝牙模块：DX-BT04（SPP），USART3 9600 8N1

## App 功能

原生 Kotlin，无第三方 UI 库，三个页面：

- **雷达页**：2D 雷达扫描图（余晖轨迹、报警圈），模式切换（雷达/手动）、报警开关、手动角度滑杆
- **串口助手页**：原始数据收发，文本/十六进制切换，发送框、指令快捷按钮、日志导出
- **连接页**：蓝牙设备扫描与连接（SPP）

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

## 系统流程图

App 与固件交互流程。

```mermaid
flowchart TD
    Start([开始]) --> Init[系统初始化<br/>STM32 + 安卓 App]
    Init --> BtConn{蓝牙 SPP<br/>连接成功？}
    BtConn -->|否| WaitConn[连接页扫描 / 重连上次设备]
    WaitConn --> BtConn
    BtConn -->|是| Mode{当前模式？}
    Mode -->|雷达模式 MODE:RADAR| Scan[舵机 0–180° 逐度扫描]
    Mode -->|手动模式 MODE:MANUAL| Manual[停在当前角度<br/>滑杆 ANG:0–180 平滑跟随]
    Scan --> Measure[激光测距采样<br/>单次约 20–30ms]
    Manual --> Measure
    Measure --> Timeout{测距超时？}
    Timeout -->|是| ErrFrame[LEVEL = ERR<br/>DIST = 40.0000 假值]
    Timeout -->|否| Level[按距离分级<br/>SAFE / CAUTION / WARNING<br/>DANGER … CRITICAL / BLIND]
    Level --> Alm{报警开关<br/>ALM_ON？}
    Alm -->|是| Buzz[蜂鸣器分级报警]
    Alm -->|否| NoBuzz[蜂鸣器关闭<br/>ALM_OFF 立即关]
    Buzz --> Send[蓝牙发送一帧 每 100ms<br/>ANG:角度,DIST:距离,LEVEL:等级]
    NoBuzz --> Send
    ErrFrame --> Send
    Send --> Parse{App 解析帧<br/>格式正确？}
    Parse -->|否| LogOnly[仅记串口日志<br/>雷达忽略]
    Parse -->|是| IsErr{LEVEL = ERR？}
    IsErr -->|是| NoPlot[假值不画点<br/>读数区灰蓝显示]
    IsErr -->|否| Plot[雷达图画点 余晖轨迹<br/>按等级着色 报警圈]
    LogOnly --> Loop{继续运行？}
    NoPlot --> Loop
    Plot --> Loop
    Loop -->|是| Mode
    Loop -->|否| End([结束 断开蓝牙])
```

## 构建

环境：JDK 17、Android SDK（platform 34、build-tools 34.0.0），minSdk 26 / targetSdk 34，AGP 8.5.2，Kotlin 1.9.24，Gradle 8.7。

```bash
cd android-app
./gradlew assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`，可直接安装（允许未知来源），覆盖安装升级。

注：仓库未包含 `gradle/wrapper/gradle-wrapper.jar`（二进制文件）。本地装有 Gradle 时在 `android-app` 目录跑一次 `gradle wrapper --gradle-version 8.7` 即可生成；或用 Android Studio 打开工程会自动补齐。

## 注意事项

- 扫描速度是物理上限：单次测距约 20–30ms，180° 逐度采样一帧要数秒，不是实时雷达。
- 舵机启动电流尖峰会拉低电压，扫着扫着蓝牙断开多半是供电问题：舵机单独供电或加大电容。
- 激光头光心尽量贴着舵机转轴装，否则图的原点会偏。

## 许可证

MIT，见 [LICENSE](LICENSE)。

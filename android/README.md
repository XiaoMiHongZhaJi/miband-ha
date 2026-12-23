# HA 腕控伴侣（Android 端）

与手环 10 Pro 上的 `HA腕控` 快应用配套使用的手机伴侣 App。
**可以和小米官方「小米运动健康」同时使用，不需要 root、不需要 AstroBox 常驻。**

## 架构

```
手环快应用 com.miband.ha (@system.interconnect)
    │  BLE（由手环框架自动建立）
    ▼
小米运动健康 com.mi.health 的 XMS_WEARABLE_SERVICE（官方中继 + 签名校验）
    │  AIDL
    ▼
本 App com.miband.ha（xms-wearable-lib 1.4 SDK）
    │  OkHttp，注入 HA 长期访问令牌
    ▼
Home Assistant REST API
```

- HA 地址与长期访问令牌**只保存在手机 App**，令牌不会写入手环快应用。
- 手机 App 扫描 HA 的 `GET /api/states`，自动推断服务动作，按需挑选并同步到手环。
- 手环按钮清单与 HA 地址通过分片消息下发，保存在快应用 `@system.storage`。
- 手环点击按钮时只发相对路径（如 `/api/services/light/toggle`），手机端补地址、补令牌、代发 HTTP、回传响应。

## 功能

- **总览**：XMS 服务 / 手环 / 手环快应用 / HA 四项实时状态；App 打开与回到前台自动刷新全部状态并检测 HA、自动完成手环授权（首次需手环点允许），成功显示「共 N 个实体」，失败显示「连接失败」；四项状态均可点击查看完整详情，「刷新状态」按钮可手动全量刷新（点击后 3 秒内防重复点击）；HA 地址与令牌配置。
- **实体**：扫描全部 HA 实体，按灯光开关 / 脚本场景 / 自动化 / 按钮 / 其他分类，支持搜索与下拉刷新，一键加入手环按钮清单；长按已添加项可确认移除。
- **手环按钮**：查看已选按钮（最多 48 个 = 8 页 × 6 个），重命名（弹框显示 ID/类型/服务调用）、上移排序、删除、清空、一键同步到手环。
- **同步悬浮窗**：默认隐藏，仅在按钮清单有未同步改动时显示于「实体」「手环按钮」页，同步成功后自动隐藏。
- **日志**：实时记录 XMS 连接、握手、消息收发、HA 请求与错误，按 D/I/W/E 阈值筛选（默认 I = INFO 及以上，D = 全部），清空、导出分享；同时落盘到 `files/logs/`。
- **常驻保活**：前台服务 + 常驻通知，避免 HyperOS 杀掉消息监听。

## 构建

环境：JDK 17/21、Android SDK platform 34 + build-tools 34.0.0、Node.js 18+、Gradle 8.7（Wrapper 已随仓库提供）。

```bash
# 1. 生成 RPK 与 APK 共用的签名（只需一次，务必备份 android/keystore/miband-ha.jks）
bash android/scripts/gen-signing.sh

# 2. 一键编译两端
bash android/scripts/build-all.sh
```

产物：
- `android/app/build/outputs/apk/release/app-release.apk`
- `quickapp/dist/com.miband.ha.release.*.rpk`

> **签名铁律**：RPK 与 APK 必须**包名一致 + 同一证书**，否则 XMS 会静默丢弃消息。
> 换签名或改包名时，必须先**彻底卸载手环上的旧快应用**，然后手环与手机各重启一次，再装新包。
> 日常升级 APK 可直接覆盖安装（签名不变）；升级 RPK 建议卸载旧包装新包，避免穿戴服务缓存旧签名指纹。

## 安装与使用

1. 手机安装 APK，开启蓝牙/附近设备/通知权限；系统设置中把本 App 设为**电池无限制 + 允许自启动**，多任务中锁定卡片。
2. 确认「小米运动健康」已连上手环，且**不用**进入"连接新手机"模式。
3. 用 AstroBox（或表盘自定义工具）把新版 `.rpk` 侧载到手环；装完**退出 AstroBox**，不需要它常驻。
4. 打开手机伴侣 App → 自动连接 XMS 并发起手环授权 → 手环上弹授权提示点**允许**（仅需一次）。
5. 总览页填写 HA 局域网地址与长期访问令牌 → 「测试连接并保存」。
6. 「实体」页点「扫描」→ 挑选要放到手环上的按钮 → 「手环按钮」页可改名/排序。
7. 在「手环按钮」页（或实体页新增按钮后）点右下角「同步到手环」→ 打开手环上的「HA 腕控」即可使用（也可先打开手环应用，手机会自动下发配置）。

## 排障

| 现象 | 原因与处理 |
|---|---|
| 手环发得出但手机无反应 | 包名/签名不一致，或穿戴服务缓存旧指纹：卸载手环旧包 + 双端重启 + 重装 |
| 注册监听报 `permission denied` | 手环授权未完成：重启 App 触发自动授权，手环上点允许 |
| 日志出现 `fingerprint verify failed` | 两端签名不同源：重跑 `gen-signing.sh`，两端都重签重装 |
| 息屏一会儿就断 | HyperOS 后台清理：电池无限制 + 自启动 + 锁后台 + 常驻通知 |
| 扫描不到实体 | 检查 HA 地址（手机可访问）、令牌是否长期有效、手机与 HA 是否同网 |
| 同步超时 | 确认手环上「HA 腕控」处于打开状态；分片下发需要几秒 |

## 目录

```
android/
├── app/libs/xms-wearable-lib_1.4_release.aar   小米官方穿戴 SDK（闭源，版权归小米）
├── app/src/main/java/com/miband/ha/companion/
│   ├── bridge/WearableBridge.kt                XMS 连接、授权与消息监听
│   ├── bridge/FetchBridgeProtocol.kt           握手 / fetch 代理 / 配置分片下发
│   ├── ha/HaApi.kt, EntityCatalog.kt           HA REST 与实体→按钮映射
│   ├── data/ConfigStore.kt, LogStore.kt        本地配置与日志落盘
│   ├── service/BridgeService.kt                常驻前台服务
│   └── ui/*                                    总览 / 实体 / 按钮 / 日志界面
└── scripts/                                     统一签名与一键构建脚本
```

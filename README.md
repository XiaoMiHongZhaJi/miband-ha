# 小米手环 10 Pro · Home Assistant 腕上控制器

把小米手环 10 Pro 变成一个 Home Assistant 遥控器：手环主界面上放几个按钮，点一下就能控制 HA 里的灯、开关、自动化、脚本、场景、输入按钮等。

> **v2.0 推荐方案：`android/` 手机伴侣 App（可与小米运动健康共存）**
> 本文档下方是 v1 的 AstroBox + FetchBridge 常驻网桥方案（会与小米官方运动健康 App 抢蓝牙连接）。
> 新版改为手机端原生伴侣 App，走小米官方 XMS 中继：可在手机端配置 HA 地址/令牌、扫描全部实体按需挑选并同步到手环，支持排序、改名与完整日志，无需 root、无需 AstroBox 常驻。
> 详见 [`android/README.md`](android/README.md)。

> 自用项目。HA 地址和令牌直接写死在代码里，不联网、不上传、不含任何第三方服务。

---

## 一、先读懂原理（很重要）

小米手环 10 Pro 跑的是小米 Vela 系统（不是 Android），而且**没有 `fetch` 能力，手环本身不能联网**。所以不可能"手环直连 HA"。

本项目采用社区已验证的方案，用手机上的现成工具当网桥，**不用你自己写手机 App**：

```
手环快应用 (JS)
   │  system.interconnect（蓝牙）
   ▼
手机 AstroBox + 「网桥 FetchBridge」插件   ← 现成工具，装一下、开监听即可
   │  HTTP（手机 WiFi 局域网）
   ▼
Home Assistant REST API
```

- 手环负责：显示按钮、把 HTTP 请求按 FetchBridge 协议打包、显示结果。
- AstroBox 网桥负责：真正发出 HTTP 请求（地址和令牌写在手环代码里，网桥只转发）。
- HA 负责：执行命令。

**前提：** 手机要在手环蓝牙范围内（蓝牙开），且手机能访问到你的 HA（同一局域网），AstroBox 保持运行并监听本应用包名。

---

## 二、目录结构

```
miband-ha/
├── README.md                     本文件
├── docs/
│   └── 部署指南.md                从零到装上手环的完整步骤
├── quickapp/                     手环快应用（本项目唯一要编译的东西）
│   ├── manifest.json             应用配置（包名、designWidth 336、权限）
│   ├── package.json              构建脚本与依赖
│   ├── .npmrc                    npm 镜像源
│   ├── src/
│   │   ├── app.ux                应用入口（初始化网桥连接）
│   │   ├── pages/index/index.ux  主界面（按钮网格）
│   │   └── common/
│   │       ├── config.js         ★ 你要改的文件：HA 地址 / 令牌 / 按钮清单
│   │       ├── fetch-bridge.js   FetchBridge v1 协议客户端（一般不用动）
│   │       └── ha-client.js      HA REST API 封装（一般不用动）
│   ├── assets/icon.png           应用图标
│   └── sign/{debug,release}/     签名证书目录（私钥 private.pem 未入库，需自备，见下）
└── .workbuddy/                   项目记录
```

> **关于签名**：`private.pem`（私钥）已被 `.gitignore` 排除、不在仓库中，避免私钥泄露。
> 从本仓库 clone 后若要自己编译，需先生成一套自签名证书，分别放到
> `quickapp/sign/debug/` 和 `quickapp/sign/release/`：
>
> ```bash
> mkdir -p quickapp/sign/debug quickapp/sign/release
> openssl req -x509 -newkey rsa:2048 -days 3650 -nodes \
>   -subj "/CN=miband-ha/O=miband-ha/C=CN" \
>   -keyout quickapp/sign/release/private.pem \
>   -out quickapp/sign/release/certificate.pem
> cp quickapp/sign/release/private.pem  quickapp/sign/debug/private.pem
> cp quickapp/sign/release/certificate.pem quickapp/sign/debug/certificate.pem
> ```
>
> 注：AstroBox 侧载快应用一般不校验签名，用任意自签名证书即可。

---

## 三、快速开始

### 1. 改配置
打开 `quickapp/src/common/config.js`，改两处：

```js
export const HA = {
  baseUrl: 'http://192.168.1.100:8123',        // ← 你的 HA 地址
  token: 'PASTE_YOUR_LONG_LIVED_ACCESS_TOKEN_HERE',  // ← 你的长期令牌
}
```

再按你的实际实体改 `BUTTONS` 数组（每个按钮对应一次 HA service 调用，文件里有常见写法速查）。

令牌获取：HA 网页 → 左下角头像 → **安全** → 长期访问令牌 → 创建令牌。建议专门建一个随手可撤销的。

### 2. 装环境、编译

```bash
cd quickapp
npm install          # 首次安装构建工具（已配置国内镜像）
npm run build        # 生成 dist/com.miband.ha.debug.xxx.rpk
```

详细环境说明见 `docs/部署指南.md`。

### 3. 手机端装网桥（一次性）

1. 手机安装 **AstroBox**（应用商店或 astrobox.online），连接手环 10 Pro。
2. AstroBox → 插件 → 插件市场 → 安装 **网桥 FetchBridge** → 重启插件。
3. 进入 FetchBridge 插件，找到你的应用包名 `com.miband.ha`，点**监听**。

### 4. 装到手环

用 AstroBox 把生成的 `.rpk` 装到手环（设备 → 安装快应用 → 选 rpk）。安装时按提示把手环切到"连接新手机/配对"模式。

### 5. 使用

手环上打开"HA 腕控"，右上角绿点表示蓝牙链路通，状态行显示"已连接 HA"即可点击按钮。

---

## 四、常见问题

见 `docs/部署指南.md` 的"排障"一节。核心排查顺序：**包名 → 网桥监听 → 蓝牙连接 → HA 地址/令牌**。

---

## 五、技术说明与致谢

- 手环端：小米 Vela 快应用（JS/UX），`aiot-toolkit` 构建。
- 联网：AstroBox NG 的 [FetchBridge](https://github.com/AstralSightStudios/AstroBox-NG-Plugin-MiWear-InterconnectFetch) 插件（v1 协议），社区项目，非小米官方。
- 本项目为个人自用示例，与小米、Home Assistant 官方无关。系统/固件更新可能导致社区方案失效。
- 令牌是敏感信息：`config.js` 里的令牌请勿提交到公开仓库；如已泄露，去 HA 撤销重建。

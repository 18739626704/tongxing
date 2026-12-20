# 同行

同行是可以自托管的双人位置与状态共享应用。两人使用 Android 客户端或手机浏览器，分别在同一台服务端注册后，可以通过邀请码建立绑定，查看对方位置和足迹，发送消息、报平安和 SOS。

## 0.11.0 手机网页版与管理台

[服务端下载与校验](https://github.com/18739626704/tongxing/releases/tag/v0.11.0-preview) · [网页使用指南](docs/web.md) · [部署与升级](docs/deploy.md)

升级服务端后打开 `/app/` 即可使用双人地图、足迹回放、消息、常用地点和求助。iPhone 和安卓浏览器都能使用，也可添加到手机桌面。网页只在前台主动授权后上报，锁屏持续记录建议保留安卓客户端。管理台 `/admin/` 新增分时上报统计、账号筛选、采样质量与中断分析。旧账号及绑定可继续使用。

[0.10.0 直连版 APK](https://github.com/18739626704/tongxing/releases/download/v0.10.0-preview/tongxing-hosted-0.10.0.apk) · [0.10.0 标准版 APK](https://github.com/18739626704/tongxing/releases/download/v0.10.0-preview/tongxing-0.10.0.apk) · [安装与切换指南](docs/preview.md) · [稳定版](https://github.com/18739626704/tongxing/releases/latest)

## 0.10.0 安卓共存体验版

登录和注册页只有一处条款勾选。地图用紫色「我」和玫红色「TA」区分双方，点击头像聚焦伴侣，点击「看我」或「看双方」切换视野。可直接查看位置时间、电量、屏幕状态和距离。点「今日足迹」可看对方的行程。绑定、授权并开启共享后，定位频率会自动跟随移动情况调整。定位诊断独立放在「设置 → 帮助与诊断」，平时无需打开。

该版本使用独立包名和本次构建的签名，不会覆盖旧版。安装前请先在旧版暂停共享并退出登录，保留绑定，避免多端交错上报。[本版完整下载、服务端与校验文件](https://github.com/18739626704/tongxing/releases/tag/v0.10.0-preview) · [历史版本](https://github.com/18739626704/tongxing/releases)

[部署教程](docs/deploy.md) · [开发与构建](docs/development.md) · [隐私与数据](docs/privacy.md) · [第三方组件](docs/third-party.md)

## 下载与使用

以下是两种安装包的区别。双方应使用同一台服务器、各自独立的账号。

| 版本 | 适合谁 | 服务器 |
| --- | --- | --- |
| 标准版 `tongxing-<版本>.apk` | 自托管用户，也可手动连接公开实例 | 登录或注册时填写 HTTPS 地址 |
| 直连版 `tongxing-hosted-<版本>.apk` | 希望免部署体验的用户 | 固定连接 `https://tongxing.byterecall.xyz`，登录和注册只填写用户名、密码 |

两版功能相同，可在同一台手机并存。同一服务器的账号可以在两版登录，绑定双方须连接同一服务器。直连版的数据由该实例处理，使用前请查看[隐私与数据](docs/privacy.md)。

## 标准版开始使用

1. 按[部署教程](docs/deploy.md)运行服务端，准备可通过 HTTPS 访问的服务器地址。
2. 两台 Android 8.0 或更新的手机安装 APK，填入相同的服务器域名或 IP，各自设置用户名和密码。
3. 一方在「设置 → 伴侣」生成二维码，另一方在同一入口扫一扫或手动输入邀请码。
4. 按应用提示授权。登录时阅读并勾选《服务条款与隐私说明》。服务器配置匹配包名和签名的高德 Android Key 后，首次打开默认使用高德，可在「图层」或设置中切换。其余情况下显示 OpenStreetMap。Wi-Fi 名称和常去地点自动报备需服务端升级至 0.10.0。

APK 已签名，可使用 Releases 同一版本下的 `SHA256SUMS` 核对完整性。安装包可以连接任意兼容的自托管实例。服务端随本仓库提供。直连实例使用个人账号注册，无需公共账号。自托管管理员可以按部署教程启用 Web 控制台。

## 功能

- 绑定双方的位置、带精度提示的地图、足迹和停留时间轴。
- 应用内消息、报平安、SOS 位置与查看回执，以及地点和行程提醒。
- 在双方授权后共享设备状态和应用使用时长。
- 标准构建同时支持高德与 OpenStreetMap。Firebase Cloud Messaging 和不带高德 SDK 的轻量包可按需构建。

## 管理控制台

自托管管理员可通过 `/admin/` 搜索和分页浏览账号、查看设备概况和绑定对象、按日期查看平滑后的足迹与移动／停留时间轴、读取当前绑定双方保留的文字消息，并通过操作日志筛选管理操作。部署与访问设置见[管理控制台说明](docs/deploy.md#web-管理控制台)。

## 源码目录

| 路径 | 内容 |
| --- | --- |
| `android/` | Android Studio 项目、客户端和单元测试 |
| `src/main/` | Spring Boot API、MyBatis-Plus 数据访问和 Flyway 迁移 |
| `src/test/` | 服务端集成测试 |
| `compose.yaml` | 服务端、MySQL 和 Caddy 的自托管配置 |
| `docs/` | 部署、开发、构建和数据说明 |

欢迎提交 Issue 和 Pull Request。提交前请阅读[贡献指南](CONTRIBUTING.md)，安全问题请参阅[安全报告方式](SECURITY.md)。

## 许可证

同行原创代码采用 [MIT 许可证](LICENSE)。第三方组件继续按[各自的许可证](docs/third-party.md)分发。

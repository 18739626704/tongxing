# 开发与构建

## 运行测试

服务端需要 JDK 21 和 Maven 3.9 或更新版本。集成测试使用内存数据库，无需设置生产环境变量。

```bash
mvn --batch-mode verify
```

管理台时间轴的漂移过滤和分段可以在仓库根目录用 Node.js 运行回归测试。

```bash
node --test src/test/js/admin-route-timeline.test.cjs
```

安卓需要 JDK 21、Android SDK Platform 35 和可用的 Android SDK 工具。首次运行 Gradle Wrapper 时需要网络访问 Maven Central、Google Maven 和 Gradle 分发站点。

```bash
cd android
./gradlew testDebugUnitTest lintDebug assembleDebug
```

可在 Android Studio 打开 `android/` 或安装 `app/build/outputs/apk/debug/app-debug.apk`。调试构建才允许访问 `http://10.0.2.2:8080`、`localhost` 或 `127.0.0.1`。本地 HTTP 调试需要在开发实例上设置 `SECURE_COOKIE=false`。真机日常使用时请连接 HTTPS 实例。

## 构建发布 APK

```bash
cd android
./gradlew assembleRelease
zipalign -p -f 4 app/build/outputs/apk/release/app-release-unsigned.apk aligned.apk
apksigner sign --ks /private/path/tongxing.p12 --out tongxing.apk aligned.apk
apksigner verify --verbose --print-certs tongxing.apk
```

`zipalign` 和 `apksigner` 在 Android SDK Build Tools 中。每个分发渠道应妥善保管自己的签名密钥，更新需要与手机已安装的版本使用同一个签名。自行签名的版本通常不能覆盖 GitHub 下载的版本。相同包名下更换签名需要先卸载，手机上的应用本地配置会被清空。请先确认服务器地址和账号凭据。

### 固定服务器直连版

```bash
cd android
./gradlew -PtongxingHosted=true testDebugUnitTest --tests app.tongxing.mobile.HostedEditionTest
./gradlew -PtongxingHosted=true lintDebug assembleRelease
```

直连版的包名为 `app.tongxing.mobile.hosted`，固定连接 `https://tongxing.byterecall.xyz`。使用与标准版相同的发布签名即可发布两种 APK。直连版若使用高德原生地图，其包名和证书指纹也需在高德平台完成授权。每个版本的 Assets 包含标准 APK、直连 APK 及对应的 `SHA256SUMS`。

### 可选构建

```bash
./gradlew assembleRelease -PtongxingAmap=false
./gradlew assembleRelease -PtongxingFirebaseConfig=/private/path/google-services.json
```

标准构建默认包含高德 SDK 和 OpenStreetMap，是否使用高德在运行时由服务端 Android Key 和客户端隐私确认决定。第一条命令构建不含高德 SDK 的轻量包，它仍默认显示 OpenStreetMap。第二条命令增加 Firebase 推送，可以与轻量选项组合。高德依赖从 Maven 仓库下载，Firebase 从指定的 JSON 提取应用配置。APK 仍需签名后才能安装，服务端需同步配置[对应的变量](deploy.md#可选配置)。任何签名私钥、Firebase 服务账号或高德 Web 服务 Key 都应保存在源码目录之外。

## 代码边界

- 安卓 `MainActivity` 负责界面流程，`Api` 统一处理连接地址、会话和请求。
- `LocationSharing` 管理定位和同步。`MainActivity.makeMap()` 依据 SDK、服务端 Android Key 和用户授权选择原生高德，其他情况下由 `LeafletMap` 渲染 OpenStreetMap。时间轴归并由 `RouteTimeline` 负责。
- 服务端 `SharingController` 负责参数校验和 API，`Security` 管理会话与 CSRF。主要授权和事务边界在 `SharingService`，地点提醒由 `SavedPlaces` 处理。
- `store/` 下是 MyBatis-Plus 实体及映射。MySQL 结构通过 `src/main/resources/db/migration/` 的 Flyway 迁移管理。已经发布的迁移不能就地修改，新增变更请增加迁移文件。

接口受配对关系和授权约束。改动绑定、共享、解绑或 SOS 时，需要兼顾旧客户端、重复请求及数据清理。

## 发布版本
同步更新根目录 `pom.xml` 的服务端版本，以及 `android/app/build.gradle` 的 `versionName` 和 `versionCode`。主分支构建通过后，在 GitHub Releases 对应版本上传标准和直连 APK、服务端 JAR 和 `SHA256SUMS`。签名 APK 和校验文件统一放在 Release 附件中。签名密钥始终保留在发布者自己的环境。

### 0.10.0 验证要点

在两台知情同意的测试手机上分别核对首次登录、重新登录、关闭高德后重启、同点位双标记、弱网重连、共享通知暂停、任务卡划掉以及系统停止。锁屏静置两小时再出门，记录首点延迟、最大点间隔、队列清空时间和耗电。分别测试仅断网络、关闭系统定位以及地下无卫星信号。观察「定位诊断」的有效点、上传及进程退出时间。无采样时不应画出虚假路段。退出或解绑后不得继续上报。服务端通过 mapConfig.wifiNamesAvailable 声明支持名称动态，旧服务器继续只显示网络类型。

### 0.10.0 共存体验版

在 android 目录运行 `./gradlew -PtongxingPreview=true assembleRelease`，直连构建另加 `-PtongxingHosted=true`。两个包名分别为 `app.tongxing.mobile.preview0100` 和 `app.tongxing.mobile.hosted.preview0100`。包名、签名指纹与高德 Key 要分别核对。发行说明见 [preview.md](preview.md)。

本次在主分支通过验证的提交上创建 `publish/0.10.0` 分支触发独立预发布流程。流水线临时产生签名，只适用于本次共存体验，私钥不归档，无法用于后续覆盖安装。正式发布须使用长期妥善保管的密钥。预发布不会替换稳定版，也不会更新服务器。

### 轨迹回归检查

- `LocationCadence` 使用单调时钟识别起步、持续移动和静止，`FixWindow` 处理迟到点与去重。定位回调和网络上传分开。后台批量点先入库，再挑选新位置上报。
- `RouteStabilizer` 与管理端 `route-timeline.js` 对照测试首点异常、终点跳变、转弯和缺口。调整规则时同步运行 Android 与 Node 测试。
- 标准体验版运行 `./gradlew -PtongxingPreview=true testDebugUnitTest lintDebug assembleRelease`。直连体验版运行 `./gradlew -PtongxingPreview=true -PtongxingHosted=true testDebugUnitTest --tests app.tongxing.mobile.HostedEditionTest assembleRelease`。
- 实机验收时，两台手机分别使用自己的账号。静止后锁屏出发，覆盖步行、等灯、骑行、断网恢复、关闭再恢复系统定位、暂停共享和跨日查看。对照时间轴、有效点数、最长缺口和电量变化。测试资料请勿包含真实坐标或身份信息。

### 0.11.0 网页回归

执行 `mvn verify`、`node --test src/test/js/*.cjs`。安装 Python Playwright 和对应的 Chromium 后运行 `python3 src/test/browser/web.py`，也可用环境变量 `TEST_CHROMIUM` 指定浏览器路径。脚本使用打包的 JAR、默认 Maven 本地仓库中的 H2、临时端口与独立内存数据库，模拟两个成员和管理员，拦截底图请求以验证降级。仅在隔离的开发环境运行。另需真机验证 Safari 桌面图标、系统权限、街道底图和锁屏后的显示。

本版在通过验证的主分支提交创建 `publish/web-0.11.0` 分支触发 Web preview 工作流，仅发布 JAR 和校验文件。Android 仍使用原有 0.10.0 安装包。

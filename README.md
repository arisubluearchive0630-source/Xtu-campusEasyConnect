<p align="center">
  <img src="Appicon.png" width="200" alt="XTU Campus Easy Connect 应用图标">
</p>

<p align="center">
  <img src="docs/assets/readme-badges.svg" width="444" alt="Android 9+ · 后台重连 · HTTPS 门户认证 · MIT License">
</p>

<h1 align="center">XTU Campus Easy Connect</h1>

<p align="center"><strong>湘潭大学校园网自动认证（上面那个是洛天依）</strong></p>

---

## 使用方式

1. 在应用设置中保存学号和密码。账号和密码加密存储在本机。
2. 在系统 Wi-Fi 设置中连接 `XTU-STUDENT` 或 `XTU-FREE`，打开系统定位并授予应用精确定位权限，以便识别 Wi-Fi 名称。
3. 在应用主页点「启动」立即认证，或点「开启后台自动登录」，再按 Home 键或锁屏。建议允许通知，以便查看后台状态，也可从通知中停止监听。

## 业务逻辑

**界面内认证。** 点「启动」或启用「启动时自动连接」后，应用沿用界面内的认证流程。应用检查 Wi-Fi，未连接时尝试连接 `XTU-STUDENT`，随后打开校园网认证页，由 WebView 填表并提交。门户出现「您已成功连接网络」时，界面显示成功。

**后台监听。** 用户在主页开启后，Android 前台服务监听 Wi-Fi 连接和系统联网状态。按 Home 键或锁屏后，服务优先处理 Android 报告需要认证、且 SSID 为 `XTU-STUDENT` 或 `XTU-FREE` 的连接。已通过联网验证的连接继续监听。若系统约 8 秒后仍未验证联网，也未报告认证门户，服务会打开可信校园门户检查是否有登录表单。回到应用界面会暂停后台认证。

**后台认证。** 服务临时把应用网络请求绑定到校园 Wi-Fi，再创建一个不可见的 WebView，打开 `https://zz.xtu.edu.cn/portal/entry/pc/authenticate`。通过 `evaluateJavascript` 复用填表脚本。表单渲染、协议勾选、弹窗「同意」按钮和页面状态分别检查，协议弹窗可以在填表前或提交后处理。账密脚本仅在 `https://zz.xtu.edu.cn` 来源运行，提交目标也须通过同源检查。

**状态与提醒。** 主界面和常驻通知显示检测及认证状态。认证失败、认证时段关闭或 Wi-Fi 需要认证但名称不可见时，会发出一次提醒，点击可打开应用。关闭通知权限时可在主界面查看状态。

**完成与重试。** 门户出现成功文案时记录认证成功。单轮最多等待 45 秒，结束后销毁 WebView 并解除网络绑定。失败时按约 2、4、8、15 分钟退避，之后最多每 15 分钟重试一次。门户提示「不在认证时段内」，或门户报告成功但系统仍未验证网络时，约 15 分钟后复查。切出校园 Wi-Fi 或回到应用界面会取消正在进行的后台认证。

前台服务可在锁屏时继续监听，但仍受 Android 和手机厂商的进程管理限制。应用被强制停止、服务被回收或手机重启后，需要重新打开应用并开启监听。[Android 前台服务文档](https://developer.android.com/develop/background-work/services/fgs)

## 内存估算

后台只监听时，整个应用进程暂估 **40–100 MiB PSS**。创建 WebView 认证时，应用与 WebView 渲染进程合计暂估 **90–200 MiB PSS**。这些是量级估算，实际占用取决于设备、Android System WebView 版本和认证页内容。销毁 WebView 后，浏览器组件仍可能保留部分缓存。

真机上可用 `adb shell dumpsys meminfo com.example.android_logininternet` 查看应用进程的 `TOTAL PSS`，再用 `adb shell dumpsys meminfo` 查看对应的 WebView 渲染进程，对比待机和认证阶段。

## 构建

使用 JDK 21、Android SDK 37 和 Build Tools 36.0.0。Windows 下运行 `.\gradlew.bat :app:assembleDebug`，其他平台运行 `./gradlew :app:assembleDebug`。

## 构建署名与许可证

由 GPT-6.3-Astra 和 GPT-6.2-Sol 构建。

本项目采用 [MIT 许可证](LICENSE)。

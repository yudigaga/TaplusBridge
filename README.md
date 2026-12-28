<p align="center">
  <img src="docs/assets/readme-banner.svg" alt="TaplusBridge · 长按识别，顺手流转。" width="100%" />
</p>

# TaplusBridge

[下载正式版](https://github.com/yudigaga/TaplusBridge/releases/latest) · [问题反馈](https://github.com/yudigaga/TaplusBridge/issues) · [文档目录](docs/README.md)

| 识别 | 流转 | 扩展 |
| --- | --- | --- |
| 原生文字、页面结构、OCR 与剪贴板 | 域名和协议规则、目标应用与四向动作 | 翻译、Google Lens 与按需解冻 |

---

本版 **0.18.6 / 124** · [更新说明](docs/release-notes-0.18.6-release.md) · [已发布版本](https://github.com/yudigaga/TaplusBridge/releases)

> **旧签名升级须知。** 从 0.15.53 或更早的公开旧签名版本升级前，请导出手动规则并记录其他设置。卸载旧版后安装新版，再启用模块并核对 LSPosed 作用域。详细步骤见[更新说明](docs/release-notes-0.15.71-release.md)。

识别结果卡片默认单击普通打开、长按打开系统小窗，手势可以互换。在「识别 → 识别结果小窗」可按像素调节宽、高、左、上。蓝框显示开窗请求，系统可能调整实际窗口。

基于 libxposed API 102 的传送门增强模块。把识别到的链接交给规则指定的应用，提供长按识别、四方向拖动、翻译和 Google Lens 识图，支持通过 Root 或 Shizuku 解冻目标应用。

支持的传送门宿主：`com.miui.contentextension` **4.1.3 / 40013**、**5.1.5 / 50015**。模块最低 Android 9；系统截图兜底要求 Android 13+，相关系统手势限主用户、主显示器。其他宿主版本需单独适配。

## 快速开始

1. 安装 Release APK，在支持 API 102 的 LSPosed 中启用模块，勾选「传送门／内容扩展」和「系统框架」，然后重启。
2. 打开模块，确认「概览 → 运行与授权」显示「系统已确认配置」。在「应用」页设置允许触发的来源应用并保存。
3. 在「规则」页添加目标应用及域名、网址或协议规则；磁力填 `magnet:`，电驴填 `ed2k:`。按需在「运行与授权」选择并授权 Root 或 Shizuku。
4. 长按内容进行识别，点击目标卡片打开。需要方向动作时，在「识别 → 长按与拖动」启用并配置，点击「保存手势」。

默认浏览器、替换翻译、识别通道、截图与补点在「识别」页设置。使用**来源应用的精确触点和原生选字工具条**，还需在 LSPosed 中勾选对应来源应用，再重启该应用。普通宿主识别和方向拖动沿用默认作用域。具体覆盖范围见[使用指南](docs/usage.md)。

## 主要功能

- **链接工具** 在「识别 → 识别增强与来源」中控制长按和剪贴板的工具卡片。关闭后仍可按规则打开链接。
- **内容与链接测试台** 支持本地分析分享文案、网盘提取码、联系方式和日程。可查看链接来源、清理结果和命中规则。
- **图片识别** 支持分享单张图片或从测试台选图。框选后可识别文字、二维码和条形码，复制或分享选区。
- **分享与清理** 支持系统文本分享，自动清理常见追踪参数，可按域名补充规则和例外。
- **应用与规则**：支持分应用识别策略、手势预设、应用卡片批量删除手动规则、导入冲突预览及本地设置备份。
- **链接流转**：按域名、协议和来源规则选择目标，支持网页、磁力、ed2k、剪贴板多链接选择与按目标分组；115 批量离线入口由用户确认提交。
- **识别与取链**：可分别设置原生文字与卡片、页面结构、OCR、服务端推荐、分词和剪贴板。可选截图兜底及松手后的补点取链，保留原文、图片与真实链接。
- **四方向拖动**：为上、下、左、右设置菜单、分享、浏览器、规则打开、识图、翻译、复制或不执行；支持自选分享目标和排序。
- **浏览器与翻译**：指定默认浏览器；翻译沿用宿主、使用本机应用或配置 AI 服务。可选接管符合条件的来源原生选字工具条。
- **Google Lens**：点击识图后上传选中图片，在模块结果页查看和切换模式，复用本轮图片会话。
- **按需运行**：本体与 Lens 进程空闲约 3 秒退出；模块保持启用，系统与宿主中的必要 Hook 继续监听。

0.15.50 起，在本轮已有有效链接且 OCR、分词满足完成条件时，减少等待在线附加推荐造成的动作延迟；没有有效链接的卡片仍保留必要等待。此前累计变化见 [0.15.50 更新说明](docs/release-notes-0.15.50-release.md)。

## 使用与文档

- [使用指南](docs/usage.md)：设置保存、来源名单、三段计时、补点、浏览器、选字工具条、翻译与 Lens。
- [文档索引](docs/README.md)：当前指南、本版技术记录及历史版本记录。
- [0.18.0 更新说明](docs/release-notes-0.18.0-release.md) · [0.16.2 更新说明](docs/release-notes-0.16.2-release.md) · [0.15.71 更新说明](docs/release-notes-0.15.71-release.md) · [0.15.53 历史发布验证](docs/2026-11-19-release-0.15.53.md)

隐藏桌面图标后，可从 **LSPosed → TaplusBridge → 模块设置**重新进入，在「概览 → 运行与授权」恢复图标。隐藏图标不关闭模块。

## 构建与验证

需要 JDK 21、Android SDK 37 和 Gradle Wrapper。用 `TAPLUS_OFFICIAL_CONFIG` 指定本机签名配置文件，配置项为 `storeFile`、`storePassword`、`keyAlias`、`keyPassword`。只运行单测和 lint 时，此变量可以指向一个不存在的文件。密钥和配置文件保存在本地。

```powershell
$env:TAPLUS_OFFICIAL_CONFIG = Join-Path $PWD 'keystore.properties'
.\gradlew.bat :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
python -m unittest discover -s tools -p 'test_*.py'
python -m unittest discover -s tools/tests -p 'test_*.py'
```

Linux 使用 `bash ./gradlew`。Release 启用 R8 裁剪、优化和混淆，交付时应归档对应的 `mapping.txt`。GitHub Actions 执行 Android 单元测试、Release lint 和两组 Python 检查，不需要正式签名密钥。

本地测试、静态宿主契约和 CI 均不能代替手机上的 LSPosed 回调、ROM 窗口与手势、Root／Shizuku、Google 网络及目标应用服务验收；不保证所有应用的隐藏链接或自绘菜单都可接管。

## 赞助

如果喜欢这个项目，欢迎请我喝杯咖啡 ☕

<a href="https://raw.githubusercontent.com/yudigaga/TaplusBridge/main/docs/assets/wechat-sponsor.png">
  <img src="https://raw.githubusercontent.com/yudigaga/TaplusBridge/main/docs/assets/wechat-sponsor.png" alt="微信赞赏码" width="360" />
</a>

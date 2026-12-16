# Moon-Cam · 月光放映室

> 胶片的手感，AI 的暗房。
>
> 你的原片，永远是你的：不覆盖、不偷传，AI 动手前先经你确认。

离线胶片相机 + 可选 AI 冲洗。原片不覆盖，成片另存版本；构图导演帮你摆对画面；AI 用你自己的 API 密钥，确认后才发送。不配 AI 也能完整拍照。

Moon · 月光放映室是一款为独立创作者做的安卓相机。拍照、录像和本地胶片滤镜完全离线，不需要账号，也不会上传照片。原片永远保留，本地滤镜版和 AI 成片都另存为新版本，你可以在相册里并排比较同一张照片的不同样子。

## 更新

**1.2.6** — 构图导演全部 54 个模板配齐参考图（新增夜景、街头、旅行、咖啡馆、台阶、行走、宠物、儿童 10 张）。

**1.2.5** — 构图导演补全：新增夜景、街头、旅行、宠物等场景模板与坐姿/行走站姿，引导线主辅层次；构图线条新增黄金螺旋、三角构图等。

**1.2.3** — 设置重构：拍摄、冲洗、配方、外观与语言、存储、帮助与关于分层清晰；显示与可操作项严格区分；文案与帮助全面更新，新增隐私说明。AI 冲洗仍使用你自己的 API 密钥。

## 功能

- **离线拍摄**：CameraX 拍照/录像，变焦、曝光补偿、对焦/曝光锁定、闪光灯、网格与水平仪；日/夜取景界面。
- **本地胶片配方**：离线滤镜配方与强度调整，本地渲染，不联网；配方封面与 210 条视觉方案（prompt 库）随应用分发。
- **版本化相册**：原片、本地滤镜版、AI 成片分开保存、互不覆盖，可并排比较；支持导入、分享、时间线浏览。
- **摄影导演**：构图线、实拍参考图（授权照片，署名见 `THIRD_PARTY_NOTICES.md`）、站姿辅助与模板包导入，在按下快门前先把画面摆对。姿态识别为可选构建（见下）。
- **可选 AI 冲洗**：你自己选择服务商并填入 API 密钥。目前代码中已接入编辑流程的服务：OpenAI、OpenCode Console、火山方舟（Seedream）、阿里云百炼（Qwen-Image）、腾讯混元、百度千帆。可灵、MiniMax 仅在目录中列出、尚未接入；Grok 尚未接入。手动模式下，照片经你确认后才发送，费用按服务商规则计算；应用内有月度预算与用量记录。模型名与价格估算以各服务商实际为准。
- **快捷方式**：快速拍照、AI 直出、快捷输入/导入提示词。
- 多语言资源：简体中文（优先）、英文、法文、日文；设置面板仍有部分中文硬编码。

## 隐私

- 不配置 AI 时，Moon 是纯本地相机：不上传照片，不需要账号，无遥测。
- 配置 AI 后，照片副本只在你确认后发送给你选择的服务商；API 密钥保存在本机安全存储中，不进入本仓库。
- 应用不允许明文流量（cleartext），`allowBackup=false`。
- 重要原片请另行备份。

## 构建

需要 JDK 21、Android SDK（Platform 37、Build Tools 37.0.0）。Gradle 由 wrapper 提供（9.6.0）。

```bash
bash scripts/fetch-assets.sh   # 拉取二进制资产（配方封面/参考图/音效，不入仓）
bash scripts/fetch-models.sh   # 拉取姿态模型（Apache-2.0，不入仓）
./gradlew :app:assembleDebug :app:lintDebug
```

构建变体（Gradle 属性）：

| 属性 | 作用 |
|---|---|
| （默认） | 普通构建，不含姿态识别 |
| `-PmoonDirectorPose=true` | 进程内姿态识别（仅 debug；上游 MediaPipe AAR 含统计传输） |
| `-PmoonIsolatedPose=true` | 姿态识别放入隔离运行时服务（推荐的姿态构建） |
| `-PmoonQaAbi=arm64-v8a` | 仅 arm64-v8a |
| `-PmoonUnsignedCandidate=true` | 生成未签名 debug 候选包 |
| `-PmoonCompressedDex=true` | 旧式 dex 打包（体积实验） |

说明：

- `applicationId` 为 `io.github.kinggoer2088.mooncam`，与私测构建的旧包名不同，不能覆盖安装私测包；旧版相册/文件名前缀的兼容读取保留在代码中。
- 相机行为、最大拍摄尺寸和厂商功能因手机而异；个别机型的高像素模式未经真机验证。
- release 构建开启 minify 与资源压缩；签名需自备 keystore（不要提交到仓库）。

## 基于与致谢

Moon-Cam 基于 [noisystyle/NXT-CAM](https://github.com/noisystyle/NXT-CAM)（MIT，见 `LICENSE-Upstream-NXT-CAM.txt`）。两张相机缩略图来自 DAZZ 复古相机仓库（MIT，见 `LICENSE-DAZZ-Thumbnails.txt`）。全部第三方材料与许可证见 `THIRD_PARTY_NOTICES.md`。

## 许可证

Moon-Cam 自有代码以 MIT License 发布，见 `LICENSE`。仓库内的第三方照片、图标、坐标与模型分别遵循其自身许可证（包括 2 张 CC BY-SA 照片，单独标注于 `THIRD_PARTY_NOTICES.md`）。

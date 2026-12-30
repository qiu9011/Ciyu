<div align="center">
  <img src="docs/ciyu.png" width="116" alt="词屿的音符与海浪图标">
  <h1>词屿 · Ciyu</h1>
  <p>在 Android 上整理本地音乐，给每一句歌词校准时间。</p>
  <p><a href="https://github.com/qiu9011/Ciyu/releases">下载安装包</a> · <a href="插件与播放器.md">插件与播放器接入</a> · <a href="examples/Ciyu-Demo.js">离线示例插件</a></p>
</div>

## 0.3.3-alpha 更新

> **0.3.2-alpha 用户请先备份，无法直接覆盖安装。** 0.3.3-alpha 更换了签名，包名仍为 `com.xjcheng.musictageditor`。卸载旧版会清除应用私有数据。请先保存编辑、检查设置中是否有待恢复的原件，备份重要文件，保留插件安装包并记下必要配置。确认可以清除旧版数据后再自行卸载、安装新版，重新授权并导入插件。暂时不方便迁移可继续使用[旧版](https://github.com/qiu9011/Ciyu/releases/tag/v0.3.2-alpha)。

- 宽屏可以一边浏览曲库一边编辑歌曲。折叠屏半开时，列表和编辑区会避开铰链。换歌前会提示处理未保存的修改。
- 切换曲库与设置时保留筛选和滚动位置。编辑页支持滑动返回，取消手势可继续编辑。横屏输入和大字号下的歌词工具也做了调整。
- 修复部分 Android 设备上按标签批量重命名时，默认模板无法生成预览的问题。

## 从椒盐音乐打开

从 0.3.2-alpha 起，公开版恢复包名 `com.xjcheng.musictageditor`。在椒盐音乐 12.9.0 的本地歌曲菜单里选择「音乐标签」，首次打开时按提示允许读取音频。「Lyrico」选项仍指向 Lyrico。

- **已装 0.3.1-alpha 公开版**　两个包可以并存。新版需要重新授权、导入插件和配置设置，确认迁移完成后再决定是否卸载旧版。
- **已装同包名应用**　0.3.0-alpha 测试包和 0.3.1 本地兼容包的签名与本次发布不同，无法直接覆盖。请先备份需要保留的数据和插件，确认可以卸载后再换装。卸载会清除应用私有数据。

## 从一首歌开始

1. 在曲库中选择音频文件、目录，或授权扫描本机音乐。支持 Android 12 及以上的 arm64-v8a 和 x86_64 设备。
2. 打开歌曲，用「歌手 - 歌名」搜索。可从不同来源分别选择标签、歌词和封面，核对勾选内容后应用。
3. 切到「歌词」，边听边打点。可以修改时间戳、平移一句或整首、校准逐字时间，也可以导入导出 LRC。原文、译文和音译共用行时间。
4. 点「保存」检查改动。首次试用建议另存副本，重要曲库请单独备份。写入前会比对原件和测试副本，写入后再回读。如果意外中断，可到设置中检查有无暂存的原件。

## 功能

- **批量整理**　长按多选，预览后逐首确认。支持补全空缺字段、按模板重命名与重复项检查。重命名只修改音频文件名。
- **响度**　测量整曲或专辑响度，写入 ReplayGain，或导出调整音量的 WAV 至 `Music/词屿/`。播放器需要支持 ReplayGain 才会应用增益标签。
- **搜索源**　内置 QQ 音乐、网易云音乐、酷狗、酷我、Apple Music、LRCLIB、lrc.red、Spotify、AMLL。不同来源提供的字段各异，可在设置中开关和检测。第三方服务可能因地区、限流或接口变化不可用。
- **插件**　在「设置 → 外部插件」导入 JS、单插件 ZIP 或合集。运行时为 [QuickJS-ng](https://github.com/quickjs-ng/quickjs)。导入后默认关闭，支持配置和移除。
- **外部编辑**　支持 Android 的 EDIT、VIEW 和 Lyrico 风格的 EDIT_TAG 请求。详见[播放器说明](插件与播放器.md)。

## 数据与权限

可仅通过系统文件选择器操作歌曲。音频读取权限用于扫描媒体库，所有文件访问权限为可选项。写入其他应用的歌曲时系统可能另行询问。诊断记录保存在本机。

搜索和批量补全会把查询词发送给启用的来源。插件可以联网并读取你为它填写的配置，请只使用可信插件。来源筛选只改变显示范围。Wi-Fi 直连和备用解析默认关闭，启用 Wi-Fi 直连会绕开 VPN 和系统代理。Spotify 官方搜索需自行配置 Client ID，回调地址为 `http://127.0.0.1:43781/callback`，使用 PKCE。请勿将账号、令牌或私有插件提交到仓库。

## 构建与测试

准备 JDK 21、Android SDK 37.1，配置 ANDROID_HOME 或本地 local.properties。Windows PowerShell 下运行

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
.\gradlew.bat assembleRelease
```

Release 默认输出未签名 APK。项目包含两种 ABI 的运行时库和 [JNI 实现](native/engine.c)。重建使用 NDK r28c 和 PowerShell 7，运行 `./native/build.ps1 -Ndk <NDK目录>`，脚本会下载并核对 QuickJS-ng 0.18.0 官方源码包。

设备测试在 `app/src/androidTest`。给 debug 包的私有目录 `files/fixture/` 放入 `examples/Ciyu-Demo.js`，可以附加 Lyrico 合集并命名为 `plugins.zip`。安装 debug 和 AndroidTest APK 后运行

```sh
adb shell am instrument -w -e plugins true com.xjcheng.musictageditor.debug.test/io.github.qiu9011.ciyu.DeviceCheck
```

## APK 签名验证

在 Android SDK Build Tools 目录中运行以下命令，将 APK 路径替换为下载文件的实际位置。

```powershell
.\apksigner.bat verify --verbose --print-certs .\Ciyu-0.3.3-alpha.apk
```

确认验签成功，并按版本核对输出中的 `Signer #1 certificate SHA-256 digest`。Release 附件中的 SHA256SUMS.txt 用于核对 APK 文件本身，每次构建的文件摘要可能不同。

- [0.3.3-alpha 公开证书](docs/ciyu-signing-cert-v2.pem)　`f50808e77b939907a011f9559893746f04263ec163a118706697d975d0792a39`
- [0.3.1-alpha、0.3.2-alpha 公开证书](docs/ciyu-signing-cert.pem)　`4fe1416e518526c40d2ba64b4391f0f0f40e90cdd502f1727e4c23479d2a7ad8`

自行构建时，运行 `./gradlew.bat assembleDebug` 可生成带调试签名的独立安装包。发布自己的版本时，可在 Android Studio 的 Generate Signed Bundle / APK 中选择 APK，创建并保管自己的密钥库。签名不同的同包名应用不能直接覆盖安装。详见 [Android 应用签名说明](https://developer.android.com/studio/publish/app-signing)。

## 开源许可

词屿的原创代码和图标采用 [Apache-2.0](LICENSE)。音频读写使用 [Kyant0 的 Android 绑定](https://github.com/Kyant0/taglib/tree/1.0.6) 与 [TagLib](https://github.com/taglib/taglib)。插件接口参考 [Lyrico-Plugins](https://github.com/Replica0110/Lyrico-Plugins)，APK 不预装第三方脚本。各依赖、插件和在线资源的权利归各自权利人。见 [第三方许可说明](app/src/main/assets/NOTICE.txt)。

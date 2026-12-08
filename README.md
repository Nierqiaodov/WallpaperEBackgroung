# Steam Wallpaper Engine for JetBrains

把 Steam 创意工坊里的 **Wallpaper Engine** 壁纸搬进 JetBrains IDE。壁纸动态铺满整个窗口，
代码、工具窗口浮在壁纸之上；透明度、暗色遮罩、填充方式、帧率都可以调。

> 注意：部分壁纸暂不受支持——应用类壁纸、依赖 Wallpaper Engine 完整渲染器的纯粒子 / 3D
> 场景等无法完整还原，详见下方「已知限制」。

---

## 功能

- 自动发现 Steam 安装目录（注册表 + 常见路径）与所有库文件夹（`libraryfolders.vdf`）
- 扫描创意工坊壁纸（`steamapps/workshop/content/431960`）与 Wallpaper Engine 项目目录
- 「Steam 壁纸」工具窗口：搜索、类型筛选、缩略图列表、实时预览
- **视频壁纸**：内置 FFmpeg（JavaCV）原生解码 H.264 MP4，GPU 合成铺满背景；JCodec 纯 Java 解码作为兜底
- **场景壁纸**：直接解包 `scene.pkg`，提取内嵌视频（高清时）或打包的背景纹理，并自动挑选最佳图层
- **图片壁纸**：读取项目 `files/` 目录里的真实大图，不再使用低分辨率缩略图
- **GIF / 预览动图**：按逻辑画布、帧偏移、disposal 规则逐帧合成
- 壁纸库与详情页的**编号可复制**（一键复制工坊 ID）
- 透明度、暗色遮罩、铺满/完整/拉伸、帧率（默认 240≈不限）、失焦暂停、启动自动恢复
- **实验性滤镜**：背景模糊、亮度、对比度、饱和度（见「实验性功能与已知问题」）
- GPU 加速：兼容图像 + D3D、缩放全部在解码线程离 EDT 完成

---

## 实验性功能与已知问题

以下图像滤镜已实现但**尚不稳定**，界面里标记为「实验性」，建议谨慎使用：

| 功能 | 状态 | 已知问题 |
|---|---|---|
| 背景模糊 | 实验性 | 使用「缩放降采样 + 高斯 + 放大」近似，**锯齿/块状明显**，非真高斯模糊；高帧率视频上开销较大 |
| 亮度 / 对比度 | 实验性 | 已用原生 `RescaleOp`，相对较快；与其它滤镜叠加时 60fps 视频可能掉帧 |
| 饱和度 | 实验性 | 逐像素 Java 循环，**开销最大**，60fps 视频上明显卡顿 |

- 启用任意滤镜时，每帧都在解码线程额外做一次图像处理，60fps 视频可能无法保持满帧（表现为掉帧/变慢）。
- 滤镜只作用于「背景壁纸」，不影响代码/文字本身的渲染。

---

## 环境要求

- JetBrains IDE **2025.1 及以上**（IntelliJ IDEA / PyCharm / WebStorm 等，依赖 IntelliJ 平台）
- Windows 优先（Steam 路径自动发现针对 Windows 调优；macOS / Linux 需手动指定路径）
- 解码所需的 FFmpeg / JavaCV / JavaCPP 原生库已随插件打包（`libs/`）

---

## 安装

1. 构建：`./gradlew buildPlugin`
2. 产物：`build/distributions/WallpaperEBackgroung-<version>.zip`
3. IDE 中打开 **Settings → Plugins → ⚙ → Install Plugin from Disk…**，选择该 zip
4. 重启 IDE

---

## 使用

1. 打开右侧 **Steam 壁纸** 工具窗口（或菜单 **Tools → Steam 壁纸库**）
2. 选中一张壁纸，点 **应用为背景**（双击列表项也可以）
3. 用 **透明度 / 调暗 / 填充** 调出合适的观感
4. **停止背景** 或快捷键 `Ctrl+Alt+Shift+W` 随时开关
5. 设置页（**Settings → Tools → Steam 壁纸**）里可以：
   - 手动指定 Steam 目录、追加自定义壁纸目录
   - 调整默认透明度、暗色遮罩、填充方式、帧率
   - 开关「启动时自动恢复上次壁纸」「失焦暂停」

---

## 工作原理

### 背景铺满

使用平台自带的 `IdeBackgroundUtil.createTemporaryBackgroundTransform` 把自定义 `Painter`
挂到主窗口上：平台在任意组件绘制不透明背景时回调画笔，于是整个 IDE 都透出壁纸，同时编辑器
文字保持可读的透明度。

### 帧来源

| 壁纸类型 | 帧来源 |
|---|---|
| 视频（mp4） | FFmpeg 原生解码，后台线程产帧 + 按视频原生帧率节拍；JCodec 兜底 |
| 场景（scene.pkg） | 解包提取内嵌视频（高分辨率时）/ 打包纹理（ARGB / RGB565 / DXT），按宽高比、透明度、分辨率评分挑选最佳图层 |
| 图片 | 读取 `files/` 目录真实图片，取最大者 |
| GIF | ImageIO 解码后按逻辑画布 / 帧偏移 / disposal 合成整帧 |

> 为什么视频不用浏览器播放？JBR 的 JCEF 构建没有包含 H.264 等专有编解码器
> （`canPlayType('video/mp4; codecs="avc1"')` 返回空），所以 MP4 必须由 FFmpeg 在进程内解码。

### 性能

- GPU 加速：兼容图像（`createCompatibleImage`）+ D3D，每组件贴图约 0.03ms
- 缩放全部在解码线程（离 EDT）完成，按窗口尺寸 COVER 预裁
- 无人工帧率上限：默认 240，EDT 自动收敛到实际可达帧率
- 实测：30fps 视频满帧 30fps；60fps 视频约 37–40fps（整窗重绘天花板）

---

## 已知限制

- **60fps 视频约 37–40fps**：整窗统一重绘受 Swing EDT 吞吐限制。整窗 60fps 需要「UI 快照
  GPU 合成」这类渲染核心改造，尚未实现。
- **实验性滤镜可能卡顿 / 锯齿**：见上方「实验性功能与已知问题」。
- **场景壁纸的粒子/3D 特效不完整**：完整特效需要 Wallpaper Engine 自身渲染器；本插件解包
  其内嵌视频与背景纹理，静态/内嵌视频场景效果最好，纯粒子场景只显示背景纹理。
- **不支持应用类壁纸**（需要启动第三方程序）。
- **没有声音**：背景只取画面帧。
- macOS / Linux 上 Steam 路径自动发现可能不完整，可在设置里手动指定。

---

## 开发

### 构建

```bash
# 需要 JDK 21
set JAVA_HOME=C:\Java\jdk-21.0.12
.\gradlew.bat --offline --console=plain buildPlugin
```

### 调试环境变量

| 变量 | 作用 |
|---|---|
| `STEAM_WALLPAPER_DEBUG` | 打开工具窗口、演示文件、自动应用一张壁纸 |
| `STEAM_WALLPAPER_DEBUG_ID` | 启动时应用指定壁纸（`workshop:<id>` 或 `local:<path>`） |
| `STEAM_WALLPAPER_DEBUG_FPS` | 输出帧率统计日志（presented / paint / prepares） |
| `STEAM_WALLPAPER_DEBUG_TEXTURES` | 场景纹理解包自检 |
| `STEAM_WALLPAPER_DEBUG_SURVEY` | 扫描并输出壁纸类型/资源分布矩阵 |

### 运行

```bash
.\gradlew.bat --offline --console=plain runIde --args="<项目路径>"
```

日志在 `build/idea-sandbox/IC-2025.1.4.1/log/idea.log`。

---

## 第三方组件

- [JavaCV](https://github.com/bytedeco/javacv) + [FFmpeg](https://ffmpeg.org/)（LGPL/GPL，随包分发）
  —— 视频原生解码
- [JavaCPP](https://github.com/bytedeco/javacpp) —— JNI 绑定
- [JCodec](https://github.com/jcodec/jcodec)（BSD 2-Clause）—— 纯 Java H.264 解码兜底
  （jar 位于 `libs/`，许可见 `libs/LICENSE-jcodec.txt`）
- [Gson](https://github.com/google/gson) —— project.json 解析

> FFmpeg 的许可证（GPL 构建）请在使用/分发前自行确认合规性。

# YiCore 15 秒宣传视频

## 运行要求

- Node.js 20 或更高版本
- FFmpeg（命令 `ffmpeg`）
- ffprobe（命令 `ffprobe`）
- 复用 `yicore-ui` 依赖中的 Playwright 与 Chromium

全新环境先执行 `npm ci --prefix yicore-ui`，再在 `yicore-ui` 中执行 `npx playwright install chromium`。

## 构建与验证

在仓库根目录执行：

```bash
node scripts/promo-video/build.mjs
node scripts/promo-video/validate-output.mjs
```

构建会生成 `artifacts/yicore-15s-promo.mp4`。时间线、画面和音频脚本共享 `timeline.mjs` 中定义的 1920×1080、30fps、15 秒参数。

构建后可直接打开 `artifacts/yicore-promo-preview.html` 播放，或者运行 `node scripts/promo-video/preview.mjs`，访问 `http://localhost:60948` 播放、拖动和下载。

## 源码与成片

- `timeline.mjs`：时长、场景边界、音画事件时刻、文案与色板。
- `scene.mjs` / `scene.html`：确定性 Canvas 画面，以及播放/暂停/拖动的画面预览。
- `render-frames.mjs`：浏览器逐帧导出 450 张 PNG。
- `synthesize-audio.mjs`：通过 WebAudio `OfflineAudioContext` 合成 128 BPM 配乐，写入 48kHz 双声道 PCM WAV。
- `build.mjs`：合成 H.264 / AAC MP4，并自动验证。
- `validate-output.mjs`：检查时长、帧数、编码、音轨、逐帧解码亮度和 AAC 解码后音量。
- `preview.mjs`：只在本地回环地址提供成片预览，支持视频 Range 请求。

所有画面与声音均由代码生成；画面中的订单、版本、哈希与事件数据是演示数据。

画面使用中文节点、校验和轨迹文案，保留 YiCore 品牌名、编译哈希与轨迹编号。

可分享的文件是 `artifacts/yicore-15s-promo.mp4`，同目录提供 `yicore-promo-poster.png`、`yicore-promo-preview.html` 与 `yicore-promo-validation.json`。

构建临时文件位于 `.tmp/promo-video`。重新渲染需要本机中文字体，如 Microsoft YaHei。

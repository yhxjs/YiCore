/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium } from '../../yicore-ui/node_modules/playwright/index.mjs';
import { VIDEO, COLORS, SCENES, COPY, EVENTS } from './timeline.mjs';
import { drawScene } from './scene.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const outputDir = path.resolve(root, process.env.PROMO_FRAMES_DIR || '.tmp/promo-video/frames');
await fs.mkdir(outputDir, { recursive: true });
for (const file of await fs.readdir(outputDir)) {
  if (/^frame-\d{5}\.png$/.test(file)) await fs.unlink(path.join(outputDir, file));
}
const browser = await chromium.launch({ headless: true });
try {
  const page = await browser.newPage({ viewport: { width: VIDEO.width, height: VIDEO.height } });
  await page.setContent(`<html><body style="margin:0"><canvas width="${VIDEO.width}" height="${VIDEO.height}"></canvas></body></html>`);
  await page.evaluate(({ source, config }) => {
    const draw = (0, eval)(`(${source})`);
    const canvas = document.querySelector('canvas');
    const ctx = canvas.getContext('2d');
    window.renderFrame = (t) => { draw(ctx, t, config); return canvas.toDataURL('image/png').split(',')[1]; };
  }, { source: drawScene.toString(), config: { VIDEO, COLORS, SCENES, COPY, EVENTS } });
  const count = Math.round(VIDEO.duration * VIDEO.fps);
  for (let frame = 0; frame < count; frame += 1) {
    const data = await page.evaluate(t => window.renderFrame(t), frame / VIDEO.fps);
    await fs.writeFile(path.join(outputDir, `frame-${String(frame).padStart(5, '0')}.png`), Buffer.from(data, 'base64'));
  }
  console.log(`Rendered ${count} frames to ${outputDir}`);
} finally {
  await browser.close();
}


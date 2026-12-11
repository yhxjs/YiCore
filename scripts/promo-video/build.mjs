/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawn, spawnSync } from 'node:child_process';
import { VIDEO } from './timeline.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const temp = path.join(root, '.tmp/promo-video');
const artifacts = path.join(root, 'artifacts');

function run(command, args) {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { cwd: root, stdio: 'inherit', windowsHide: true });
    child.once('error', reject);
    child.once('close', code => code === 0 ? resolve() : reject(new Error(`${command} exited ${code}`)));
  });
}

// Validate tools before removing this task's disposable intermediate files.
for (const tool of ['ffmpeg', 'ffprobe']) {
  const result = spawnSync(tool, ['-version'], { stdio: 'ignore', windowsHide: true });
  if (result.error) throw result.error;
  if (result.status !== 0) throw new Error(`${tool} is unavailable`);
}
await fs.rm(temp, { recursive: true, force: true });
await fs.mkdir(artifacts, { recursive: true });
await run(process.execPath, ['scripts/promo-video/render-frames.mjs']);
await run(process.execPath, ['scripts/promo-video/synthesize-audio.mjs']);

const video = path.join(artifacts, 'yicore-15s-promo.mp4');
await run('ffmpeg', [
  '-hide_banner', '-loglevel', 'warning', '-nostats', '-y',
  '-framerate', String(VIDEO.fps), '-i', path.join(temp, 'frames/frame-%05d.png'),
  '-i', path.join(temp, 'audio.wav'),
  '-c:v', 'libx264', '-preset', 'medium', '-crf', '18', '-pix_fmt', 'yuv420p',
  '-c:a', 'aac', '-b:a', '192k', '-t', String(VIDEO.duration),
  '-movflags', '+faststart', video
]);
await fs.copyFile(path.join(temp, 'frames/frame-00449.png'), path.join(artifacts, 'yicore-promo-poster.png'));
await run(process.execPath, ['scripts/promo-video/validate-output.mjs']);
console.log(`Video: ${video}`);
console.log('Preview: node scripts/promo-video/preview.mjs');

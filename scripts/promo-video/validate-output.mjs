/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { VIDEO, SCENES, EVENTS } from './timeline.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const output = path.join(root, 'artifacts/yicore-15s-promo.mp4');
function run(command, args) {
  const result = spawnSync(command, args, { cwd: root, encoding: 'utf8', windowsHide: true, maxBuffer: 8 * 1024 * 1024 });
  if (result.error) throw result.error;
  assert.equal(result.status, 0, `${command}: ${result.stderr}`);
  return { stdout: result.stdout, stderr: result.stderr };
}

assert.equal(SCENES[0].start, 0);
assert.equal(SCENES.at(-1).end, VIDEO.duration);
SCENES.forEach((scene, i) => {
  assert.ok(scene.end > scene.start);
  if (i) assert.equal(scene.start, SCENES[i - 1].end);
});
const info = JSON.parse(run('ffprobe', ['-v', 'error', '-count_frames', '-show_streams', '-show_format', '-of', 'json', output]).stdout);
const video = info.streams.find(stream => stream.codec_type === 'video');
const audio = info.streams.find(stream => stream.codec_type === 'audio');
assert.ok(video && audio, 'Video and audio streams are required');
assert.equal(video.width, VIDEO.width);
assert.equal(video.height, VIDEO.height);
assert.equal(video.r_frame_rate, `${VIDEO.fps}/1`);
assert.equal(video.codec_name, 'h264');
assert.equal(video.pix_fmt, 'yuv420p');
assert.equal(Number(video.nb_read_frames), VIDEO.duration * VIDEO.fps);
assert.ok(Math.abs(Number(info.format.duration) - VIDEO.duration) < 0.001, 'Container must be exactly 15 seconds');
assert.ok(Math.abs(Number(video.duration) - VIDEO.duration) < 0.001, 'Video stream duration must match');
assert.ok(Math.abs(Number(audio.duration) - VIDEO.duration) < 0.001, 'Audio stream duration must match');
assert.equal(audio.codec_name, 'aac');
assert.equal(Number(audio.sample_rate), 48000);
assert.equal(audio.channels, 2);

// Check decoded luma for every frame; non-empty PNG files alone cannot detect blank frames.
const decoded = run('ffmpeg', ['-hide_banner', '-v', 'error', '-xerror', '-i', output,
  '-vf', 'signalstats,metadata=print:key=lavfi.signalstats.YAVG:file=-', '-an', '-f', 'null', '-']).stdout;
const levels = [...decoded.matchAll(/lavfi\.signalstats\.YAVG=([\d.]+)/g)].map(match => Number(match[1]));
assert.equal(levels.length, VIDEO.duration * VIDEO.fps);
assert.ok(levels.every(level => level > 18), 'A decoded frame is unexpectedly dark or empty');

const volumeLog = run('ffmpeg', ['-hide_banner', '-i', output, '-vn', '-af', 'volumedetect', '-f', 'null', '-']).stderr;
const peak = Number(volumeLog.match(/max_volume: ([\d.-]+) dB/)?.[1]);
const mean = Number(volumeLog.match(/mean_volume: ([\d.-]+) dB/)?.[1]);
assert.ok(Number.isFinite(peak) && peak <= -1, `Decoded AAC exceeds -1dBFS: ${peak}dB`);
assert.ok(Number.isFinite(mean) && mean > -45, 'Soundtrack is silent or too quiet');

const keyTimes = [0.5, 2.5, EVENTS.checks[2] + 0.4, EVENTS.lock + 0.5, EVENTS.trace.at(-1) + 0.3, VIDEO.duration - 1 / VIDEO.fps];
const hashes = [];
for (const time of keyTimes) {
  const frame = Math.floor(time * VIDEO.fps + 1e-6);
  const png = await fs.readFile(path.join(root, `.tmp/promo-video/frames/frame-${String(frame).padStart(5, '0')}.png`));
  assert.equal(png.subarray(0, 8).toString('hex'), '89504e470d0a1a0a');
  assert.equal(png.readUInt32BE(16), VIDEO.width);
  assert.equal(png.readUInt32BE(20), VIDEO.height);
  hashes.push(createHash('sha256').update(png).digest('hex'));
}
assert.equal(new Set(hashes).size, keyTimes.length, 'Key scenes must show different content');
const report = {
  duration: Number(info.format.duration), width: video.width, height: video.height,
  fps: VIDEO.fps, frames: Number(video.nb_read_frames), sampleRate: Number(audio.sample_rate),
  channels: audio.channels, decodedPeakDbFS: peak, decodedMeanDbFS: mean,
  minFrameLuma: Math.min(...levels), bytes: Number(info.format.size), keyTimes
};
await fs.writeFile(path.join(root, 'artifacts/yicore-promo-validation.json'), JSON.stringify(report, null, 2) + '\n');
console.log('promo video validation passed');
console.log(JSON.stringify(report, null, 2));

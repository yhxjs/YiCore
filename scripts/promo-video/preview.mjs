/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const files = {
  '/': ['artifacts/yicore-promo-preview.html', 'text/html; charset=utf-8'],
  '/yicore-15s-promo.mp4': ['artifacts/yicore-15s-promo.mp4', 'video/mp4'],
  '/yicore-promo-poster.png': ['artifacts/yicore-promo-poster.png', 'image/png'],
  '/scene.html': ['scripts/promo-video/scene.html', 'text/html; charset=utf-8'],
  '/scene.mjs': ['scripts/promo-video/scene.mjs', 'text/javascript; charset=utf-8'],
  '/timeline.mjs': ['scripts/promo-video/timeline.mjs', 'text/javascript; charset=utf-8']
};
const server = http.createServer((request, response) => {
  const asset = files[new URL(request.url, 'http://localhost').pathname];
  if (!asset || !['GET', 'HEAD'].includes(request.method)) {
    response.writeHead(404); response.end(); return;
  }
  const file = path.join(root, asset[0]);
  fs.stat(file, (error, stat) => {
    if (error) { response.writeHead(404); response.end('Build the video first.'); return; }
    let start = 0, end = stat.size - 1;
    const range = request.headers.range;
    if (range) {
      const match = range.match(/^bytes=(\d+)-(\d*)$/);
      if (!match || Number(match[1]) >= stat.size || (match[2] && Number(match[2]) < Number(match[1]))) {
        response.writeHead(416, { 'Content-Range': `bytes */${stat.size}` }); response.end(); return;
      }
      start = Number(match[1]);
      if (match[2]) end = Math.min(Number(match[2]), end);
    }
    const headers = { 'Content-Type': asset[1], 'Accept-Ranges': 'bytes', 'Content-Length': end - start + 1, 'Cache-Control': 'no-store' };
    if (range) headers['Content-Range'] = `bytes ${start}-${end}/${stat.size}`;
    response.writeHead(range ? 206 : 200, headers);
    if (request.method === 'HEAD') response.end();
    else fs.createReadStream(file, { start, end }).on('error', () => response.destroy()).pipe(response);
  });
});
server.listen(60948, '127.0.0.1', () => console.log('Preview: http://localhost:60948'));
server.on('error', error => { console.error(error.message); process.exitCode = 1; });

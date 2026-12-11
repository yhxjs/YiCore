/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
export const VIDEO = { width: 1920, height: 1080, fps: 30, duration: 15 };

export const COLORS = {
  bg: '#0b1118',
  panel: '#101923',
  grid: '#20313b',
  text: '#e7eef5',
  muted: '#9eb1bd',
  accent: '#6ed9c8',
  accentBright: '#b9fff2',
  warning: '#f5c76a'
};

export const SCENES = [
  { id: 'ir', start: 0, end: 3, label: '可视化编排' },
  { id: 'validate', start: 3, end: 7, label: '严格校验' },
  { id: 'release', start: 7, end: 11, label: '不可变发布' },
  { id: 'trace', start: 11, end: 15, label: '有序追溯' }
];

export const COPY = {
  headline: '让每条规则，都能被验证、发布、追溯。',
  footer: 'YiCore · 严格、可发布、可追溯的规则与组件编排'
};

// Seconds on the shared audio/visual timeline.
export const EVENTS = {
  assemble: 2.15,
  checks: [3.65, 4.65, 5.65],
  publish: SCENES[2].start,
  lock: 8.25,
  snapshot: 9.5,
  trace: [11.15, 11.65, 12.15, 12.65],
  outro: 13.2
};

export const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
export const easeOutCubic = (t) => 1 - (1 - clamp(t, 0, 1)) ** 3;
export const easeInOutSine = (t) => -(Math.cos(Math.PI * clamp(t, 0, 1)) - 1) / 2;

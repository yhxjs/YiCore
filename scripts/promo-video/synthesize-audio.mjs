/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium } from '../../yicore-ui/node_modules/playwright/index.mjs';
import { VIDEO, SCENES, EVENTS } from './timeline.mjs';

const scriptPath = fileURLToPath(import.meta.url);
const root = path.resolve(path.dirname(scriptPath), '../..');
const sampleRate = 48000;
const channels = 2;

// This function runs entirely in Chromium; every source is synthesized in Web Audio.
export async function renderAudio({ VIDEO, SCENES, EVENTS, sampleRate }) {
  const context = new OfflineAudioContext(2, Math.round(VIDEO.duration * sampleRate), sampleRate);
  const beat = 60 / 128;
  const compressor = context.createDynamicsCompressor();
  compressor.threshold.value = -14;
  compressor.knee.value = 6;
  compressor.ratio.value = 2;
  compressor.attack.value = 0.007;
  compressor.release.value = 0.12;
  const master = context.createGain();
  master.gain.setValueAtTime(0, 0);
  master.gain.linearRampToValueAtTime(1, 0.025);
  master.gain.setValueAtTime(1, VIDEO.duration - 0.65);
  master.gain.linearRampToValueAtTime(0, VIDEO.duration);
  compressor.connect(master);
  master.connect(context.destination);

  const delay = context.createDelay(1);
  delay.delayTime.value = beat / 2;
  const delayFilter = context.createBiquadFilter();
  delayFilter.type = 'lowpass';
  delayFilter.frequency.value = 2400;
  const feedback = context.createGain();
  feedback.gain.value = 0.23;
  delay.connect(delayFilter);
  delayFilter.connect(compressor);
  delayFilter.connect(feedback);
  feedback.connect(delay);

  function route(node, pan, send) {
    const panner = context.createStereoPanner();
    panner.pan.value = pan;
    node.connect(panner);
    panner.connect(compressor);
    if (send) {
      const wet = context.createGain();
      wet.gain.value = send;
      panner.connect(wet);
      wet.connect(delay);
    }
  }

  function tone(start, duration, frequency, level, options = {}) {
    const oscillator = context.createOscillator();
    const envelope = context.createGain();
    const attack = options.attack ?? 0.006;
    const end = Math.min(start + duration, VIDEO.duration);
    oscillator.type = options.type ?? 'sine';
    oscillator.frequency.setValueAtTime(frequency, start);
    oscillator.detune.value = options.detune ?? 0;
    if (options.slide) oscillator.frequency.exponentialRampToValueAtTime(options.slide, end);
    envelope.gain.setValueAtTime(0, start);
    envelope.gain.linearRampToValueAtTime(level, start + attack);
    if (options.sustain) {
      envelope.gain.setValueAtTime(level, Math.max(start + attack, end - options.sustain));
      envelope.gain.linearRampToValueAtTime(0, end);
    } else {
      envelope.gain.exponentialRampToValueAtTime(0.00001, end - 0.003);
      envelope.gain.linearRampToValueAtTime(0, end);
    }
    if (options.cutoff) {
      const filter = context.createBiquadFilter();
      filter.type = 'lowpass';
      filter.frequency.setValueAtTime(options.cutoff, start);
      if (options.cutoffEnd) filter.frequency.exponentialRampToValueAtTime(options.cutoffEnd, end);
      oscillator.connect(filter);
      filter.connect(envelope);
    } else {
      oscillator.connect(envelope);
    }
    route(envelope, options.pan ?? 0, options.send ?? 0);
    oscillator.start(start);
    oscillator.stop(end);
  }

  const noise = context.createBuffer(1, sampleRate, sampleRate);
  const samples = noise.getChannelData(0);
  let seed = 0x5949434f;
  for (let index = 0; index < samples.length; index += 1) {
    seed ^= seed << 13;
    seed ^= seed >>> 17;
    seed ^= seed << 5;
    samples[index] = (seed >>> 0) / 0xffffffff * 2 - 1;
  }

  function tap(start, duration, level, frequency, pan = 0, sweep = 0, send = 0.06) {
    const source = context.createBufferSource();
    const filter = context.createBiquadFilter();
    const envelope = context.createGain();
    source.buffer = noise;
    filter.type = 'bandpass';
    filter.Q.value = 0.8;
    filter.frequency.setValueAtTime(frequency, start);
    if (sweep) filter.frequency.exponentialRampToValueAtTime(sweep, start + duration);
    envelope.gain.setValueAtTime(0, start);
    envelope.gain.linearRampToValueAtTime(level, start + 0.003);
    envelope.gain.exponentialRampToValueAtTime(0.00001, start + duration - 0.002);
    envelope.gain.linearRampToValueAtTime(0, start + duration);
    source.connect(filter);
    filter.connect(envelope);
    route(envelope, pan, send);
    source.start(start);
    source.stop(start + duration);
  }

  function kick(start, strength = 1) {
    const oscillator = context.createOscillator();
    const envelope = context.createGain();
    oscillator.frequency.setValueAtTime(175, start);
    oscillator.frequency.exponentialRampToValueAtTime(51, start + 0.045);
    oscillator.frequency.exponentialRampToValueAtTime(43, start + 0.29);
    envelope.gain.setValueAtTime(0, start);
    envelope.gain.linearRampToValueAtTime(0.56 * strength, start + 0.002);
    envelope.gain.exponentialRampToValueAtTime(0.24 * strength, start + 0.06);
    envelope.gain.exponentialRampToValueAtTime(0.0001, start + 0.29);
    oscillator.connect(envelope);
    route(envelope, 0, 0);
    oscillator.start(start);
    oscillator.stop(start + 0.3);
    tap(start, 0.014, 0.11 * strength, 3600, 0, 0, 0);
  }

  function snare(start, strength = 1) {
    tone(start, 0.13, 185, 0.16 * strength, { slide: 95, attack: 0.002 });
    tap(start, 0.16, 0.4 * strength, 1800, -0.08, 1200, 0.05);
    tap(start + 0.008, 0.09, 0.13 * strength, 5800, 0.12, 0, 0.04);
  }

  function whoosh(end, level = 0.13) {
    const start = end - 0.3;
    const source = context.createBufferSource();
    const filter = context.createBiquadFilter();
    const envelope = context.createGain();
    const panner = context.createStereoPanner();
    source.buffer = noise;
    filter.type = 'bandpass';
    filter.Q.value = 0.6;
    filter.frequency.setValueAtTime(520, start);
    filter.frequency.exponentialRampToValueAtTime(7200, end);
    envelope.gain.setValueAtTime(0, start);
    envelope.gain.linearRampToValueAtTime(level * 0.2, end - 0.13);
    envelope.gain.linearRampToValueAtTime(level, end - 0.015);
    envelope.gain.linearRampToValueAtTime(0, end + 0.025);
    panner.pan.setValueAtTime(-0.45, start);
    panner.pan.linearRampToValueAtTime(0.45, end);
    source.connect(filter);
    filter.connect(envelope);
    envelope.connect(panner);
    panner.connect(compressor);
    source.start(start);
    source.stop(end + 0.025);
  }

  function impact(start, strength = 1) {
    kick(start, strength);
    tap(start, 0.24, 0.27 * strength, 1150, 0, 380, 0.13);
    tone(start, 0.42, 98, 0.17 * strength, { slide: 49, attack: 0.003 });
    tone(start + 0.012, 0.24, 293.665, 0.065 * strength, {
      type: 'triangle', cutoff: 1800, cutoffEnd: 350, pan: -0.2, send: 0.18
    });
  }

  const chords = [
    [146.832, 174.614, 220, 329.628],
    [116.541, 146.832, 174.614, 220],
    [130.813, 164.814, 195.998, 293.665],
    [146.832, 174.614, 220, 329.628]
  ];

  SCENES.forEach((scene, index) => {
    chords[index].forEach((frequency, note) => {
      for (const side of [-1, 1]) {
        tone(scene.start, Math.min(scene.end - scene.start + 0.45, VIDEO.duration - scene.start),
          frequency, 0.013, {
            type: 'triangle', attack: 0.18, sustain: 0.55, cutoff: 1450 + index * 250,
            pan: side * (0.3 + note * 0.1), detune: side * 4, send: 0.13
          });
      }
    });

    // Reset the downbeat at each camera cut; eight-note bass and plucks drive the shot.
    const end = Math.min(scene.end, EVENTS.outro);
    const bassSteps = [0, 0, 7, 0, 0, 12, 7, 0];
    for (let pulse = 0; scene.start + pulse * beat < end - 0.1; pulse += 1) {
      const start = scene.start + pulse * beat;
      if (index === 0 || pulse > 0) kick(start, pulse % 4 === 0 ? 1 : 0.84);
      if (pulse % 2 === 1) snare(start, index === 0 ? 0.72 : 0.9);
      for (let half = 0; half < 2; half += 1) {
        const step = pulse * 2 + half;
        const at = start + half * beat / 2;
        if (at >= end - 0.1) continue;
        const frequency = chords[index][0] / 2 * 2 ** (bassSteps[step % 8] / 12);
        tone(at + 0.018, 0.205, frequency, half ? 0.24 : 0.18, {
          attack: 0.005, sustain: 0.105
        });
        tone(at + 0.018, 0.19, frequency, 0.075, {
          type: 'sawtooth', attack: 0.005, sustain: 0.1,
          cutoff: 900 + index * 200, cutoffEnd: 180, send: 0.025
        });
        const note = index === 3 ? [0, 2, 3, 1][step % 4] : step % 4;
        tone(at + 0.012, 0.145, chords[index][note] * (index === 3 ? 4 : 2),
          step % 4 === 0 ? 0.082 : 0.065, {
            type: 'sawtooth', attack: 0.003, sustain: 0.1,
            cutoff: 2100 + index * 550, cutoffEnd: 650,
            pan: (step % 2 ? 1 : -1) * (0.2 + index * 0.1), send: 0.17
          });
        tap(at, half && pulse % 2 ? 0.095 : 0.035, half ? 0.1 : 0.066,
          7800, half ? 0.32 : -0.32, 0, 0.025);
      }
      if (index >= 2 && pulse % 2 === 1 && start + beat * 0.75 < end - 0.1) {
        tap(start + beat * 0.75, 0.026, 0.06, 8600, 0.42, 0, 0.015);
      }
    }
    if (index > 0) {
      whoosh(scene.start);
      impact(scene.start, index === 2 ? 1.05 : 0.96);
    }
  });

  whoosh(EVENTS.assemble, 0.1);
  impact(EVENTS.assemble, 0.98);
  tone(EVENTS.assemble + 0.04, 0.28, 587.33, 0.075, {
    type: 'triangle', pan: 0.25, send: 0.2
  });

  EVENTS.checks.forEach((start, index) => {
    tap(start, 0.045, 0.2, 2100 + index * 700, (index - 1) * 0.22, 0, 0.06);
    tone(start, 0.22, [587.33, 698.46, 880][index], 0.12, {
      type: 'triangle', attack: 0.003, sustain: 0.15,
      pan: (index - 1) * 0.22, send: 0.16
    });
  });

  tone(EVENTS.publish, 0.2, 261.626, 0.09, {
    type: 'triangle', slide: 1046.504, send: 0.2, pan: -0.3
  });
  tone(EVENTS.publish + 0.12, 0.45, 783.991, 0.07, { send: 0.22, pan: 0.3 });
  tone(EVENTS.publish + 0.21, 0.4, 1046.504, 0.055, { send: 0.2, pan: 0.45 });

  tap(EVENTS.lock, 0.035, 0.28, 1750, -0.15, 0, 0.04);
  tap(EVENTS.lock + 0.06, 0.03, 0.19, 2900, 0.15, 0, 0.04);
  tone(EVENTS.lock, 0.21, 130.813, 0.17, { slide: 65.406, attack: 0.003 });
  tone(EVENTS.lock + 0.06, 0.28, 391.995, 0.075, { send: 0.14 });

  tap(EVENTS.snapshot, 0.11, 0.16, 1500, -0.4, 6200, 0.08);
  tone(EVENTS.snapshot, 0.25, 659.255, 0.11, { send: 0.18, pan: 0.3 });
  tone(EVENTS.snapshot + 0.035, 0.24, 987.767, 0.06, { send: 0.13, pan: 0.45 });

  EVENTS.trace.forEach((start, index) => {
    tap(start, 0.03, 0.17, 2000 + index * 550, -0.45 + index * 0.3, 0, 0.04);
    tone(start, 0.25, [587.33, 698.46, 880, 1318.51][index], 0.12, {
      type: 'triangle', attack: 0.003, sustain: 0.16,
      pan: -0.45 + index * 0.3, send: 0.18
    });
  });

  whoosh(EVENTS.outro, 0.17);
  impact(EVENTS.outro, 1.1);
  snare(EVENTS.outro, 0.55);
  [293.665, 440, 587.33, 659.255].forEach((frequency, index) => {
    tone(EVENTS.outro + index * 0.045, VIDEO.duration - EVENTS.outro - index * 0.045,
      frequency, 0.085 - index * 0.012, {
        type: 'triangle', attack: 0.008, sustain: 1.1,
        cutoff: 2300, cutoffEnd: 700, send: 0.27, pan: (index - 1.5) * 0.25
      });
  });
  tone(EVENTS.outro + 0.025, 1.7, 73.416, 0.23, { attack: 0.012, sustain: 1.2 });

  const rendered = await context.startRendering();
  const left = rendered.getChannelData(0);
  const right = rendered.getChannelData(1);
  let rawPeak = 0;
  for (let index = 0; index < rendered.length; index += 1) {
    rawPeak = Math.max(rawPeak, Math.abs(left[index]), Math.abs(right[index]));
  }
  const scale = 0.75 / rawPeak;
  const pcm = new Uint8Array(rendered.length * 4);
  const view = new DataView(pcm.buffer);
  let peak = 0;
  let sumSquares = 0;
  for (let index = 0; index < rendered.length; index += 1) {
    for (let channel = 0; channel < 2; channel += 1) {
      const value = (channel ? right[index] : left[index]) * scale;
      const encoded = Math.round(value * 32767);
      view.setInt16((index * 2 + channel) * 2, encoded, true);
      peak = Math.max(peak, Math.abs(encoded) / 32768);
      sumSquares += (encoded / 32768) ** 2;
    }
  }
  const chunks = [];
  for (let index = 0; index < pcm.length; index += 32768) {
    chunks.push(String.fromCharCode(...pcm.subarray(index, index + 32768)));
  }
  return {
    base64: btoa(chunks.join('')),
    frames: rendered.length,
    rawPeak,
    peak,
    rms: Math.sqrt(sumSquares / (rendered.length * 2))
  };
}

export async function synthesizeAudio() {
  const browser = await chromium.launch({ headless: true });
  try {
    const page = await browser.newPage();
    const result = await page.evaluate(renderAudio, { VIDEO, SCENES, EVENTS, sampleRate });
    const pcm = Buffer.from(result.base64, 'base64');
    const header = Buffer.alloc(44);
    header.write('RIFF', 0);
    header.writeUInt32LE(36 + pcm.length, 4);
    header.write('WAVE', 8);
    header.write('fmt ', 12);
    header.writeUInt32LE(16, 16);
    header.writeUInt16LE(1, 20);
    header.writeUInt16LE(channels, 22);
    header.writeUInt32LE(sampleRate, 24);
    header.writeUInt32LE(sampleRate * channels * 2, 28);
    header.writeUInt16LE(channels * 2, 32);
    header.writeUInt16LE(16, 34);
    header.write('data', 36);
    header.writeUInt32LE(pcm.length, 40);
    const output = path.join(root, '.tmp/promo-video/audio.wav');
    await fs.mkdir(path.dirname(output), { recursive: true });
    await fs.writeFile(output, Buffer.concat([header, pcm]));
    console.log(JSON.stringify({
      output, duration: result.frames / sampleRate, sampleRate, channels, bitsPerSample: 16,
      peak: result.peak, peakDbFS: 20 * Math.log10(result.peak),
      rms: result.rms, rmsDbFS: 20 * Math.log10(result.rms), rawPeak: result.rawPeak
    }, null, 2));
    return output;
  } finally {
    await browser.close();
  }
}

if (process.argv[1] && path.resolve(process.argv[1]) === scriptPath) await synthesizeAudio();

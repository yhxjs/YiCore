<!--

    Copyright (c) 2026 YiCore Contributors
    SPDX-License-Identifier: MIT

-->
<template>
  <div class="auth-shell__flow" aria-hidden="true">
    <svg
      class="auth-flow"
      viewBox="0 0 360 230"
      preserveAspectRatio="xMidYMid meet"
      focusable="false"
    >
      <defs>
        <marker
          id="auth-flow-arrow"
          viewBox="0 0 6 6"
          refX="5"
          refY="3"
          markerWidth="6"
          markerHeight="6"
          orient="auto"
        >
          <path class="auth-flow__arrow" d="M0 0 L6 3 L0 6" />
        </marker>
        <marker
          id="auth-flow-return-arrow"
          viewBox="0 0 6 6"
          refX="5"
          refY="3"
          markerWidth="6"
          markerHeight="6"
          orient="auto"
        >
          <path class="auth-flow__return-arrow" d="M0 0 L6 3 L0 6" />
        </marker>
      </defs>

      <g class="auth-flow__paths">
        <path class="auth-flow__bed" d="M66 103 L84 103" />
        <path class="auth-flow__bed" d="M142 103 L174 51" />
        <path class="auth-flow__bed" d="M142 103 L174 155" />
        <path class="auth-flow__bed" d="M232 51 L292 103" />
        <path class="auth-flow__bed" d="M232 155 L292 103" />
        <path
          class="auth-flow__return-bed"
          data-flow-path="return"
          d="M321 118 C321 214 37 214 37 118"
        />

        <path class="auth-flow__scan" d="M66 103 L84 103" />
        <path class="auth-flow__scan" d="M142 103 L174 51" />
        <path class="auth-flow__scan" d="M142 103 L174 155" />
        <path class="auth-flow__scan" d="M232 51 L292 103" />
        <path class="auth-flow__scan" d="M232 155 L292 103" />
        <path
          class="auth-flow__return-scan"
          data-flow-path="return"
          d="M321 118 C321 214 37 214 37 118"
        />
      </g>

      <g class="auth-flow__packets">
        <rect
          class="auth-flow__packet auth-flow__packet--request"
          data-flow-packet="request"
          x="-5"
          y="-2"
          width="10"
          height="4"
          rx="2"
        >
          <animateMotion
            path="M66 103 L84 103"
            dur=".72s"
            repeatCount="indefinite"
          />
        </rect>
        <rect
          class="auth-flow__packet auth-flow__packet--condition"
          data-flow-packet="condition"
          x="-5"
          y="-2"
          width="10"
          height="4"
          rx="2"
        >
          <animateMotion
            path="M142 103 L174 51"
            dur="1.35s"
            repeatCount="indefinite"
          />
        </rect>
        <rect
          class="auth-flow__packet auth-flow__packet--condition"
          data-flow-packet="condition"
          x="-5"
          y="-2"
          width="10"
          height="4"
          rx="2"
        >
          <animateMotion
            path="M232 51 L292 103"
            dur="1.35s"
            begin="-.68s"
            repeatCount="indefinite"
          />
        </rect>
        <rect
          class="auth-flow__packet auth-flow__packet--script"
          data-flow-packet="script"
          x="-5"
          y="-2"
          width="10"
          height="4"
          rx="2"
        >
          <animateMotion
            path="M142 103 L174 155"
            dur="1.45s"
            begin="-.42s"
            repeatCount="indefinite"
          />
        </rect>
        <rect
          class="auth-flow__packet auth-flow__packet--script"
          data-flow-packet="script"
          x="-5"
          y="-2"
          width="10"
          height="4"
          rx="2"
        >
          <animateMotion
            path="M232 155 L292 103"
            dur="1.45s"
            begin="-1.14s"
            repeatCount="indefinite"
          />
        </rect>
        <rect
          class="auth-flow__packet auth-flow__packet--return"
          data-flow-packet="return"
          x="-6"
          y="-2"
          width="12"
          height="4"
          rx="2"
        >
          <animateMotion
            path="M321 118 C321 214 37 214 37 118"
            dur="2.05s"
            repeatCount="indefinite"
          />
        </rect>
      </g>

      <g class="auth-flow__node" data-flow-node="caller">
        <rect x="8" y="88" width="58" height="30" rx="4" />
        <text x="37" y="103">调用方</text>
      </g>
      <g class="auth-flow__node auth-flow__node--entry" data-flow-node="entry">
        <rect x="84" y="88" width="58" height="30" rx="4" />
        <text x="113" y="103">入口</text>
      </g>
      <g class="auth-flow__node" data-flow-node="condition">
        <rect x="174" y="36" width="58" height="30" rx="4" />
        <text x="203" y="51">条件</text>
      </g>
      <g class="auth-flow__node" data-flow-node="script">
        <rect x="174" y="140" width="58" height="30" rx="4" />
        <text x="203" y="155">脚本</text>
      </g>
      <g class="auth-flow__node" data-flow-node="trace">
        <rect x="292" y="88" width="58" height="30" rx="4" />
        <text x="321" y="103">轨迹</text>
      </g>

      <g class="auth-flow__ports">
        <circle class="auth-flow__port" cx="66" cy="103" r="3" />
        <circle class="auth-flow__port" cx="84" cy="103" r="3" />
        <circle class="auth-flow__port" cx="142" cy="103" r="3" />
        <circle class="auth-flow__port" cx="174" cy="51" r="3" />
        <circle class="auth-flow__port" cx="174" cy="155" r="3" />
        <circle class="auth-flow__port" cx="232" cy="51" r="3" />
        <circle class="auth-flow__port" cx="232" cy="155" r="3" />
        <circle class="auth-flow__port" cx="292" cy="103" r="3" />
        <circle class="auth-flow__port" cx="321" cy="118" r="3" />
        <circle class="auth-flow__port" cx="37" cy="118" r="3" />
      </g>
    </svg>
  </div>
</template>

<style scoped>
.auth-shell__flow {
  display: flex;
  width: min(100%, 520px);
  height: auto;
  aspect-ratio: 360 / 230;
  align-items: center;
  align-self: center;
  margin: 20px 0;
}

.auth-flow {
  display: block;
  width: 100%;
  height: 100%;
  overflow: visible;
}

.auth-flow__bed,
.auth-flow__scan,
.auth-flow__return-bed,
.auth-flow__return-scan,
.auth-flow__arrow,
.auth-flow__return-arrow {
  fill: none;
  stroke-linecap: round;
  stroke-linejoin: round;
  vector-effect: non-scaling-stroke;
}

.auth-flow__bed {
  stroke: rgb(49 95 213 / 24%);
  stroke-width: 5;
}

.auth-flow__scan {
  marker-end: url("#auth-flow-arrow");
  stroke: rgb(139 178 255 / 78%);
  stroke-dasharray: 3 8;
  stroke-width: 1.2;
  animation: auth-flow-forward 0.95s linear infinite;
  will-change: stroke-dashoffset;
}

.auth-flow__return-bed {
  stroke: rgb(255 255 255 / 13%);
  stroke-dasharray: 8 7;
  stroke-width: 5;
}

.auth-flow__return-scan {
  marker-end: url("#auth-flow-return-arrow");
  stroke: rgb(226 235 255 / 72%);
  stroke-dasharray: 3 10;
  stroke-width: 1.2;
  animation: auth-flow-return 1.25s linear infinite;
  will-change: stroke-dashoffset;
}

.auth-flow__arrow {
  stroke: #8bb2ff;
  stroke-width: 1.2;
}

.auth-flow__return-arrow {
  stroke: #e2ebff;
  stroke-width: 1.2;
}

.auth-flow__node rect {
  fill: #202b40;
  stroke: rgb(255 255 255 / 38%);
  stroke-width: 1;
  vector-effect: non-scaling-stroke;
}

.auth-flow__node--entry rect {
  fill: rgb(49 95 213 / 32%);
  stroke: #78a1fa;
}

.auth-flow__node text {
  fill: rgb(255 255 255 / 90%);
  font-size: 11px;
  font-weight: 600;
  text-anchor: middle;
  dominant-baseline: middle;
}

.auth-flow__port {
  fill: #172033;
  stroke: #78a1fa;
  stroke-width: 1.5;
  vector-effect: non-scaling-stroke;
}

.auth-flow__packet {
  opacity: 0.96;
}

.auth-flow__packet--request {
  fill: #8bb2ff;
  filter: drop-shadow(0 0 2.5px rgb(80 136 255 / 95%));
}

.auth-flow__packet--condition {
  fill: #70e1d0;
  filter: drop-shadow(0 0 2.5px rgb(66 211 190 / 88%));
}

.auth-flow__packet--script {
  fill: #ffc56b;
  filter: drop-shadow(0 0 2.5px rgb(255 181 73 / 84%));
}

.auth-flow__packet--return {
  fill: #f4f7ff;
  filter: drop-shadow(0 0 3px rgb(220 231 255 / 92%));
}

@keyframes auth-flow-forward {
  to {
    stroke-dashoffset: -22;
  }
}

@keyframes auth-flow-return {
  to {
    stroke-dashoffset: 26;
  }
}

@media (prefers-reduced-motion: reduce) {
  .auth-flow__scan,
  .auth-flow__return-scan {
    animation: none !important;
  }

  .auth-flow__packet {
    display: none;
  }
}

@media (max-width: 899px) {
  .auth-shell__flow {
    display: none;
  }
}
</style>

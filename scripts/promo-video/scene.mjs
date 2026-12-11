/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
// One deterministic drawing function drives both the preview and exported frames.
export function drawScene(ctx, t, { VIDEO, COLORS: C, SCENES, COPY, EVENTS }) {
  const { width: W, height: H } = VIDEO;
  const clamp = v => Math.min(1, Math.max(0, v));
  const out = v => 1 - (1 - clamp(v)) ** 5;
  const smooth = v => -(Math.cos(Math.PI * clamp(v)) - 1) / 2;
  const mix = (a, b, p) => a + (b - a) * p;
  const fract = v => v - Math.floor(v);
  const rand = i => fract(Math.sin(i * 91.734 + 17.42) * 41873.13);
  const age = at => Math.max(0, t - at);
  const pulse = (at, duration = .65) => t >= at ? Math.exp(-age(at) * 7 / duration) : 0;
  const sans = '"Microsoft YaHei", "Segoe UI", sans-serif';
  const mono = 'Consolas, "Microsoft YaHei", sans-serif';

  function text(s, x, y, size = 28, color = C.text, weight = 500, font = sans, align = 'left') {
    ctx.font = `${weight} ${size}px ${font}`; ctx.fillStyle = color;
    ctx.textAlign = align; ctx.fillText(s, x, y); ctx.textAlign = 'left';
  }
  function line(x1, y1, x2, y2, color = C.accent, width = 2) {
    ctx.strokeStyle = color; ctx.lineWidth = width;
    ctx.beginPath(); ctx.moveTo(x1, y1); ctx.lineTo(x2, y2); ctx.stroke();
  }
  function dot(x, y, radius = 4, color = C.accentBright) {
    ctx.fillStyle = color; ctx.beginPath(); ctx.arc(x, y, radius, 0, Math.PI * 2); ctx.fill();
  }
  function path(points, color = C.accent, width = 2, close = false) {
    ctx.beginPath(); points.forEach((p, i) => i ? ctx.lineTo(p.x, p.y) : ctx.moveTo(p.x, p.y));
    if (close) ctx.closePath(); ctx.strokeStyle = color; ctx.lineWidth = width; ctx.stroke();
  }
  function project(x, y, z, cx, cy, yaw, tilt, scale = 1) {
    const rx = x * Math.cos(yaw) + z * Math.sin(yaw);
    const rz = z * Math.cos(yaw) - x * Math.sin(yaw);
    const ry = y * Math.cos(tilt) - rz * Math.sin(tilt);
    const depth = y * Math.sin(tilt) + rz * Math.cos(tilt);
    const k = 900 / (1000 + depth);
    return { x: cx + rx * k * scale, y: cy + ry * k * scale, k: k * scale };
  }
  // The existing YiCore vector mark, drawn as paths rather than a bitmap asset.
  function mark(x, y, size, color = C.accentBright) {
    ctx.save(); ctx.translate(x - size / 2, y - size / 2); ctx.scale(size / 64, size / 64);
    ctx.fillStyle = color;
    for (const d of [
      'M13 15c8 0 15 5 19 13l-6 6c-3-6-7-10-13-12V15Z',
      'M51 15c-8 0-15 5-19 13l6 6c3-6 7-10 13-12V15Z',
      'M27 31h10c2 8 0 15-5 21-5-6-7-13-5-21Z'
    ]) ctx.fill(new Path2D(d));
    ctx.fillStyle = C.bg; ctx.fill(new Path2D('m32 25 7 7-7 7-7-7 7-7Z'));
    ctx.restore();
  }
  function shock(cx, cy, at, radius = 640) {
    const p = clamp(age(at) / .8);
    if (t < at || p === 1) return;
    ctx.save(); ctx.globalAlpha *= (1 - p) ** 2 * .8;
    ctx.strokeStyle = C.accent; ctx.lineWidth = mix(12, 1, p);
    ctx.beginPath(); ctx.ellipse(cx, cy, mix(55, radius, out(p)), mix(35, radius * .67, out(p)), -.08, 0, Math.PI * 2); ctx.stroke();
    ctx.restore();
  }
  function cornerFrame(x, y, w, h, color = C.accent) {
    const l = 22;
    [[x,y,1,1],[x+w,y,-1,1],[x,y+h,1,-1],[x+w,y+h,-1,-1]].forEach(([px,py,sx,sy]) => {
      line(px,py,px+sx*l,py,color,2); line(px,py,px,py+sy*l,color,2);
    });
  }

  ctx.setTransform(1, 0, 0, 1, 0, 0); ctx.globalAlpha = 1;
  ctx.fillStyle = C.bg; ctx.fillRect(0, 0, W, H);
  // A focused light source and a perspective construction plane give the engine depth.
  const light = ctx.createRadialGradient(1270, 500, 15, 1270, 500, 710);
  light.addColorStop(0, '#11312f'); light.addColorStop(.45, C.panel); light.addColorStop(1, C.bg);
  ctx.fillStyle = light; ctx.fillRect(0, 0, W, H);
  ctx.save(); ctx.globalAlpha = .22;
  for (let i = -14; i <= 14; i++) line(1040 + i * 36, 330, 1040 + i * 155, H, C.grid, 1);
  for (let i = 0; i < 15; i++) { const y = 330 + (i / 14) ** 2 * 780; line(0, y, W, y, C.grid, 1); }
  for (let i = 0; i < 160; i++) dot(rand(i) * W, rand(i + 312) * H, .7, C.muted);
  ctx.restore();

  const scene = Math.max(0, SCENES.findIndex(s => t >= s.start && t < s.end));
  const index = t >= VIDEO.duration ? SCENES.length - 1 : scene;
  const outro = out((t - EVENTS.outro) / .65);
  const entry = out((t - SCENES[index].start) / .48);
  const exit = index < 3 ? 1 - smooth((t - SCENES[index].end + .22) / .22) : 1 - outro;

  ctx.save(); ctx.globalAlpha = 1 - outro;
  text('YiCore  奕枢', 100, 87, 32, C.text, 700);
  text('规则与组件编排', W - 100, 87, 22, C.muted, 500, sans, 'right');
  line(100, 118, W - 100, 118, C.grid, 1);
  ctx.restore();

  if (index < 3) {
    const titles = [['复杂规则', '一线成序'], ['先验证', '再运行'], ['锁定版本', '稳定执行']];
    const details = ['可视化创作，让执行关系清晰可见', '变量、限制与引用，逐项严格校验', '精确版本与编译哈希，随发布固定'];
    ctx.save(); ctx.globalAlpha = entry * exit;
    ctx.translate(-(1 - entry) * 100, 0);
    text(`${String(index + 1).padStart(2, '0')}  /  ${SCENES[index].label}`, 105, 241, 26, C.accent, 600);
    text(titles[index][0], 95, 410, 124, C.text, 900);
    text(titles[index][1], 95, 563, 124, C.accentBright, 900);
    line(104, 614, 174, 614, C.accent, 5);
    text(details[index], 105, 666, 26, C.muted);
    ctx.restore();
  }

  // Fragment paths contract into a clear, Chinese-labelled rule chain.
  if (t < 7.55) {
    const a = smooth((t - .6) / (EVENTS.assemble - .6));
    const push = out((t - SCENES[1].start) / .52);
    const depart = out((t - SCENES[2].start) / .5);
    const cx = mix(1290, 1270, push), cy = mix(535, 455, push);
    const yaw = mix(.48 - t * .085, -.17, push);
    const tilt = mix(-.16, .05, push);
    const scale = mix(1.1, 1.2, push) * (1 - depart * .6);
    ctx.save(); ctx.globalAlpha = 1 - depart;
    for (let i = 0; i < 70; i++) {
      const angle = i * 2.399 + t * .055;
      const radius = mix(680 + rand(i + 7) * 150, 280 + rand(i + 2) * 190, a);
      const p1 = project(Math.cos(angle)*radius, Math.sin(angle)*radius*.7, (rand(i+120)-.5)*200, cx,cy,yaw,tilt,scale);
      const p2 = project(Math.cos(angle+.12)*radius, Math.sin(angle+.12)*radius*.7, (rand(i+120)-.5)*200, cx,cy,yaw,tilt,scale);
      ctx.save(); ctx.globalAlpha *= mix(.14,.22,a); line(p1.x,p1.y,p2.x,p2.y,C.accent,1); ctx.restore();
    }
    const nodes = [
      { label:'顺序编排', note:'按序执行', x:-370,y:0,z:0 },
      { label:'动作组件', note:'金额计算', x:-160,y:-195,z:20 },
      { label:'条件判断', note:'金额大于零', x:-160,y:195,z:-20 },
      { label:'隔离脚本', note:'计算小计', x:170,y:-195,z:-10 },
      { label:'子链调用', note:'结算链 · 1.4.2', x:170,y:195,z:20 },
      { label:'执行结果', note:'汇合输出', x:385,y:0,z:0 }
    ];
    const points = nodes.map((node,i) => {
      const angle = i * 1.08 + .1;
      return project(mix(Math.cos(angle)*660,node.x,a),mix(Math.sin(angle)*460,node.y,a),mix((rand(i+88)-.5)*360,node.z,a),cx,cy,yaw,tilt,scale);
    });
    [[0,1],[0,2],[1,3],[2,4],[3,5],[4,5]].forEach(([from,to],i) => {
      const p = points[from], q = points[to], reveal = out((t - .72 - i * .13) / .6);
      const startX = p.x + 85*p.k, endX = q.x - 85*q.k;
      ctx.save(); ctx.globalAlpha *= reveal;
      ctx.strokeStyle = C.accent; ctx.lineWidth = 2;
      ctx.beginPath(); ctx.moveTo(startX,p.y); ctx.bezierCurveTo(startX+65,p.y,endX-65,q.y,endX,q.y); ctx.stroke();
      if (a > .8) {
        const u = fract(t*.95 - i*.17), v = 1-u;
        const bx = v**3*startX + 3*v*v*u*(startX+65) + 3*v*u*u*(endX-65) + u**3*endX;
        const by = (v**3+3*v*v*u)*p.y + (3*v*u*u+u**3)*q.y;
        dot(bx,by,4,C.accentBright);
      }
      ctx.restore();
    });
    points.forEach((p,i) => {
      const validAt = EVENTS.checks[Math.min(2,Math.floor(i/2))];
      const valid = out((t - validAt) / .2);
      const w = 194*p.k, h = 105*p.k;
      ctx.save(); ctx.translate(p.x,p.y);
      ctx.fillStyle = C.bg; ctx.fillRect(-w/2,-h/2,w,h);
      ctx.strokeStyle = valid ? C.accentBright : C.grid; ctx.lineWidth = valid ? 2.5 : 1.5;
      ctx.strokeRect(-w/2,-h/2,w,h);
      cornerFrame(-w/2,-h/2,w,h,valid ? C.accentBright : C.accent);
      text(nodes[i].label,0,3*p.k,28*p.k,C.text,700,sans,'center');
      text(nodes[i].note,0,33*p.k,17*p.k,C.muted,500,sans,'center');
      if (valid) dot(w/2-10,-h/2+10,4);
      ctx.restore();
    });
    shock(cx,cy,EVENTS.assemble,610);
    if (t > 2.15) {
      ctx.save(); ctx.globalAlpha *= clamp((t-2.15)/.15) * (1-push);
      text('结构收束 · 严格规则模型',cx,852,25,C.accentBright,500,sans,'center'); ctx.restore();
    }
    if (t >= 3) {
      const labels = ['变量契约','执行限制','精确引用'];
      const values = ['数值类型与方向匹配','深度 ≤ 16 · 步骤 ≤ 256','结算链 · 精确版本 1.4.2'];
      labels.forEach((label,i) => {
        const at = EVENTS.checks[i], p = out((t-at)/.24), x = 100 + i*594, y = 835;
        ctx.save(); ctx.globalAlpha *= push;
        line(x,y-64,x+534,y-64,p ? C.accent : C.grid,2);
        text(label,x+46,y,32,p ? C.text : C.muted,700);
        text(values[i],x+46,y+46,23,C.muted);
        ctx.strokeStyle = p ? C.accentBright : C.grid; ctx.lineWidth = 2;
        ctx.beginPath(); ctx.arc(x+12,y-12,14,0,Math.PI*2); ctx.stroke();
        if (p) {
          ctx.save(); ctx.globalAlpha *= p; path([{x:x+4,y:y-12},{x:x+10,y:y-6},{x:x+21,y:y-20}],C.accentBright,3);
          ctx.restore();
        }
        ctx.restore();
      });
    }
    ctx.restore();
  }

  // The publication shot compresses the graph into a rotating compiled volume.
  if (t >= 7 && t < 11.25) {
    const enter = out((t-7)/.45), leave = smooth((t-10.85)/.4);
    const lock = out((t-EVENTS.lock)/.18);
    const cx = 1280, cy = 508;
    const yaw = t < EVENTS.lock ? .5+(t-7)*1.4 : .5+(EVENTS.lock-7)*1.4;
    const tilt = -.36, scale = mix(1.8,1.32,enter) + pulse(EVENTS.lock)*.045;
    ctx.save(); ctx.globalAlpha = enter*(1-leave);
    const corners = [];
    for (const z of [-150,150]) for (const y of [-150,150]) for (const x of [-150,150]) corners.push(project(x,y,z,cx,cy,yaw,tilt,scale));
    for (let i = 0; i < 8; i++) for (let j = i+1; j < 8; j++) {
      if ([1,2,4].includes(i^j)) {
        ctx.save(); ctx.globalAlpha *= .45+lock*.4;
        path([corners[i],corners[j]],lock ? C.accentBright : C.accent,2.5); ctx.restore();
      }
    }
    for (let r = 0; r < 3; r++) {
      const ring = [];
      for (let i = 0; i <= 100; i++) {
        const angle = i/100*Math.PI*2;
        ring.push(project(Math.cos(angle)*(290+r*26),Math.sin(angle)*(290+r*26),0,cx,cy,
          lock ? .35 : t*.65+r*.22,-.68+r*.15,1.2));
      }
      ctx.save(); ctx.globalAlpha *= .18 + lock*.13; path(ring,C.accent,r===0 ? 2 : 1); ctx.restore();
    }
    mark(cx,cy,160,C.accentBright);
    corners.forEach(p=>dot(p.x,p.y,lock ? 5 : 3));
    shock(cx,cy,EVENTS.lock,700);
    shock(cx,cy,EVENTS.snapshot,750);
    ctx.save(); ctx.globalAlpha *= lock; text('不可变版本',cx,775,34,C.accentBright,700,sans,'center'); ctx.restore();
    text('编译哈希',cx,815,21,C.muted,500,sans,'center');
    const hash = t >= EVENTS.lock ? '7f3a9c2e84b1d650a29c' : Array.from({length:20},(_,i)=>Math.floor(rand(i+Math.floor(t*32))*16).toString(16)).join('');
    text(hash,cx,855,28,C.accentBright,500,mono,'center');
    const snapshot = out((t-EVENTS.snapshot)/.22);
    text(snapshot > 0 ? '执行快照 0042 · 已激活' : '执行快照 0041 · 待切换',cx,916,26,snapshot ? C.text : C.muted,500,sans,'center');
    ctx.restore();
    ctx.save(); ctx.globalAlpha = enter*(1-leave);
    text('精确版本  1.4.2',105,775,34,C.text,700);
    text(t < EVENTS.lock ? '正在固定发布引用闭包' : '链、脚本与引用，版本已固定',105,830,25,C.muted);
    ctx.restore();
  }

  if (t >= 11 && t < EVENTS.outro+.35) {
    const enter = out((t-11)/.4), leave = out((t-EVENTS.outro)/.35);
    ctx.save(); ctx.globalAlpha = enter*(1-leave);
    text('04  /  有序追溯',105,237,26,C.accent,600);
    text('每一步，都有迹可循。',98,397,100,C.text,900);
    text('轨迹编号  01JY-7F3A-9C2E',110,472,27,C.muted,500,mono);
    const nodes = [
      { label:'请求接入',note:'输入金额 128.00',x:285,y:660 },
      { label:'契约通过',note:'变量、限制、引用',x:735,y:760 },
      { label:'版本解析',note:'结算链 · 1.4.2',x:1185,y:660 },
      { label:'执行完成',note:'小计 128.00',x:1635,y:760 }
    ];
    nodes.forEach((n,i) => {
      const p = out((t-EVENTS.trace[i])/.2);
      if(i) {
        const a=nodes[i-1]; ctx.save(); ctx.globalAlpha *= .35;
        path([{x:a.x,y:a.y},{x:mix(a.x,n.x,.5),y:a.y},{x:mix(a.x,n.x,.5),y:n.y},{x:n.x,y:n.y}],C.accent,2); ctx.restore();
        if (p) path([{x:a.x,y:a.y},{x:mix(a.x,n.x,.5),y:a.y},{x:mix(a.x,n.x,.5),y:n.y},{x:n.x,y:n.y}],C.accentBright,3);
      }
      ctx.save(); ctx.globalAlpha *= mix(.18,1,p);
      const radius = mix(25,18,p)+pulse(EVENTS.trace[i]) * 10;
      ctx.strokeStyle = C.accent; ctx.lineWidth = 2; ctx.beginPath(); ctx.arc(n.x,n.y,radius,0,Math.PI*2); ctx.stroke();
      dot(n.x,n.y,7);
      text(String(i+1).padStart(2,'0'),n.x,n.y-100,48,C.accentBright,700,mono,'center');
      text(n.label,n.x,n.y+70,36,C.text,700,sans,'center');
      text(n.note,n.x,n.y+110,23,C.muted,500,sans,'center');
      ctx.restore();
    });
    ctx.restore();
  }

  if (t >= EVENTS.outro) {
    const p = out((t-EVENTS.outro)/.5);
    // The same engine mark expands into the final brand lockup on the musical impact.
    ctx.save(); ctx.globalAlpha = p;
    const halo = ctx.createRadialGradient(1420,455,30,1420,455,460);
    halo.addColorStop(0,'#17463e'); halo.addColorStop(1,C.bg);
    ctx.fillStyle=halo; ctx.fillRect(0,145,W,820);
    ctx.translate((1-p)*70,0);
    mark(1435,440,390,C.accentBright);
    text('YiCore',110,552,215,C.text,900,'"Segoe UI", sans-serif');
    text('奕枢',120,653,68,C.accentBright,700);
      text(COPY.headline,120,793,46,C.text,600);
    text('严格、可发布、可追溯的规则与组件编排',120,862,29,C.muted);
    line(120,708,620,708,C.accent,4);
    ctx.restore();
    shock(1435,440,EVENTS.outro,750);
  }

  // One progress line, with Chinese chapter names instead of internal enum names.
  const trackY = 997;
  ctx.save(); ctx.globalAlpha = 1-outro;
  line(100,trackY,1820,trackY,C.grid,1);
  line(100,trackY,100+1720*clamp(t/VIDEO.duration),trackY,C.accent,3);
  SCENES.forEach((s,i) => text(s.label,100+i*444,1044,21,i===index ? C.accentBright : C.muted));
  ctx.restore();
  // A directional light slit marks each camera handoff; no repeated full-screen flashes.
  for (const cut of [SCENES[1].start, SCENES[2].start, SCENES[3].start]) {
    const p = (t - cut) / .38;
    if (p < 0 || p > 1) continue;
    const x = mix(-250, W + 350, out(p));
    ctx.save(); ctx.globalAlpha = Math.sin(p * Math.PI) * .65;
    ctx.translate(x,0); ctx.rotate(.12);
    const slit = ctx.createLinearGradient(-110,0,12,0);
    slit.addColorStop(0,'#6ed9c800'); slit.addColorStop(.87,'#6ed9c828'); slit.addColorStop(1,C.accentBright);
    ctx.fillStyle=slit; ctx.fillRect(-110,-300,122,H+700);
    ctx.restore();
  }
  ctx.globalAlpha=1; ctx.setTransform(1,0,0,1,0,0);
}

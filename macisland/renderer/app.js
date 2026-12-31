'use strict';
// Кіт і острівець. Без API (у браузері для перевірки) усе працює, крім музики/буфера.
const host = window.api || { mouse() {}, notify() {}, copy() {}, music: async () => ({ app: null }), clips: async () => [], onClips() {} };
const $ = s => document.querySelector(s), $$ = s => [...document.querySelectorAll(s)];
const rnd = (a, b) => a + Math.random() * (b - a);

/* ================= острівець ================= */
const island = $('#island'), hint = $('#hint');
let tab = null, closeTimer = 0, openTimer = 0, hovering = false, lastActive = Date.now();
const poke = () => { lastActive = Date.now(); };

function setOpen(v) {
  island.classList.toggle('open', v); island.classList.toggle('small', !v);
  island.classList.toggle('nopanel', v && !tab);
  if (v) poke();
}
island.addEventListener('mouseenter', () => {
  hovering = true; host.mouse(true); clearTimeout(closeTimer); poke();
  openTimer = setTimeout(() => { setOpen(true); wake(); }, 120);
});
island.addEventListener('mouseleave', () => {
  hovering = false; host.mouse(false); clearTimeout(openTimer);
  closeTimer = setTimeout(() => { if (!hovering && !document.activeElement.matches('textarea,input')) { tab = null; showTab(null); setOpen(false); } }, 700);
});
island.addEventListener('mousemove', poke);

function showTab(t) {
  tab = t;
  $$('#tabs button[data-tab]').forEach(b => b.classList.toggle('on', b.dataset.tab === t));
  $$('section').forEach(s => s.classList.toggle('on', s.id === 'p-' + t));
  island.classList.toggle('nopanel', island.classList.contains('open') && !t);
  if (t === 'music') refreshMusic(); if (t === 'weather') loadWeather();
  if (t === 'clip') host.clips().then(renderClips);
}
$$('#tabs button[data-tab]').forEach(b => b.addEventListener('click', () => { poke(); wake(); showTab(tab === b.dataset.tab ? null : b.dataset.tab); }));

/* годинник */
function tick() { const d = new Date(); $('#clock').textContent = d.toLocaleTimeString('uk-UA', { hour: '2-digit', minute: '2-digit' }); }
tick(); setInterval(tick, 1000);

/* музика */
async function refreshMusic() {
  const r = await host.music('info');
  $('#track').textContent = !r.app ? 'Нічого не грає' : (r.title || 'Тиша');
  if (r.app) hint.textContent = r.playing ? '♪ ' + (r.title || '') : '';
}
for (const [id, cmd] of [['#m-prev', 'prev'], ['#m-toggle', 'toggle'], ['#m-next', 'next']])
  $(id).addEventListener('click', async () => { await host.music(cmd); setTimeout(refreshMusic, 400); });
setInterval(() => { if (tab === 'music') refreshMusic(); }, 4000);

/* таймер */
let tEnd = 0;
function fmt(s) { return String(Math.floor(s / 60)).padStart(2, '0') + ':' + String(s % 60).padStart(2, '0'); }
$$('[data-min]').forEach(b => b.addEventListener('click', () => { tEnd = Date.now() + b.dataset.min * 60000; cat.act('look'); }));
$('#t-stop').addEventListener('click', () => { tEnd = 0; $('#tleft').textContent = '25:00'; hint.textContent = ''; });
setInterval(() => {
  if (!tEnd) return;
  const left = Math.max(0, Math.round((tEnd - Date.now()) / 1000));
  $('#tleft').textContent = fmt(left); hint.textContent = '⏱ ' + fmt(left);
  if (left === 0) { tEnd = 0; hint.textContent = 'Час вийшов!'; host.notify('Таймер', 'Час вийшов!'); wake(); cat.alarm(); setTimeout(() => { hint.textContent = ''; }, 8000); }
}, 500);

/* нотатки (лише локально, у цьому вікні) */
const note = $('#note'); note.value = localStorage.getItem('note') || '';
note.addEventListener('input', () => { localStorage.setItem('note', note.value); poke(); });

/* буфер: тільки текст, 8 останніх, у пам'яті */
function renderClips(list) {
  const ul = $('#cliplist'); ul.textContent = '';
  if (!list.length) { ul.innerHTML = '<li class="empty">Скопіюй щось: тут з’явиться історія</li>'; return; }
  for (const t of list) { const li = document.createElement('li'); li.textContent = t.replace(/\s+/g, ' ').slice(0, 80); li.title = 'Скопіювати знову';
    li.addEventListener('click', () => { host.copy(t); li.textContent = 'Скопійовано ✓'; }); ul.appendChild(li); }
}
host.onClips(l => { renderClips(l); cat.act('look'); });

/* погода (open-meteo, без ключа) */
const wmo = c => c === 0 ? '☀️ ясно' : c < 3 ? '⛅ мінлива хмарність' : c < 50 ? '☁️ хмарно' : c < 70 ? '🌧 дощ' : c < 80 ? '❄️ сніг' : c < 95 ? '🌦 злива' : '⛈ гроза';
async function loadWeather() {
  const city = localStorage.getItem('city'); $('#city').value = city || '';
  if (!city) { $('#wnow').textContent = 'Вкажи своє місто'; return; }
  $('#wnow').textContent = '…';
  try {
    const g = await (await fetch('https://geocoding-api.open-meteo.com/v1/search?count=1&language=uk&name=' + encodeURIComponent(city))).json();
    if (!g.results) { $('#wnow').textContent = 'Місто не знайдено'; return; }
    const { latitude, longitude, name } = g.results[0];
    const w = await (await fetch(`https://api.open-meteo.com/v1/forecast?current=temperature_2m,weather_code&latitude=${latitude}&longitude=${longitude}`)).json();
    $('#wnow').textContent = `${name}: ${Math.round(w.current.temperature_2m)}° ${wmo(w.current.weather_code)}`;
  } catch { $('#wnow').textContent = 'Немає інтернету'; }
}
$('#w-go').addEventListener('click', () => { localStorage.setItem('city', $('#city').value.trim()); loadWeather(); });
$('#city').addEventListener('keydown', e => { if (e.key === 'Enter') $('#w-go').click(); });

$('#pet').addEventListener('click', () => { poke(); wake(); cat.pet(); });

/* ================= кіт ================= */
const cvs = $('#cat'), ctx = cvs.getContext('2d'); ctx.imageSmoothingEnabled = false;
const S = 2, GROUND = 74;
const sheet = new Image(); sheet.src = '../cat/cat.png';
let meta = null;
fetch('../cat/cat.json').then(r => r.json()).then(j => { meta = j; });

const cat = {
  x: 260, face: 1, anim: 'sit', f: 0, ft: 0, q: [], timer: 0, target: null, sleeping: false, speedMul: 1,
  // поставити анімацію; once — одноразова, далі наступна з черги
  play(a) { if (this.anim !== a) { this.anim = a; this.f = 0; this.ft = 0; } },
  act(a, secs) { this.target = null; this.q = []; this.play(a); this.timer = secs || 0; this.sleeping = false; },
  limit() { const half = island.classList.contains('open') ? 190 : 52; return [260 - half, 260 + half]; },
  pet() { this.act('wiggle', 2.2); const h = $('#heart'); h.style.left = (this.x - 6) + 'px'; h.classList.remove('pop'); void h.offsetWidth; h.classList.add('pop'); },
  alarm() { this.act('jump'); this.q = ['swat', 'wiggle']; this.timer = 0; },
  say() {},
};
function wake() { if (cat.sleeping || ['lie_down', 'sleep'].includes(cat.anim)) { cat.sleeping = false; cat.act('stretch'); cat.q = ['sit']; } }

function plan() {
  const idle = (Date.now() - lastActive) / 1000;
  // коли нічого не робить довго: іде до центру, лягає і спить на острівку
  if (idle > 25 && !hovering) {
    const mid = 260 + rnd(-30, 30);
    if (Math.abs(cat.x - mid) > 6) { cat.target = mid; cat.q = ['lie_down', 'sleep']; cat.play('walk'); cat.after = 'sleep'; return; }
    cat.act('lie_down'); cat.q = ['sleep']; cat.sleeping = true; return;
  }
  const r = Math.random();
  if (r < .28) cat.act('sit', rnd(3, 6));
  else if (r < .42) cat.act('look', rnd(2.5, 4.5));
  else if (r < .56) cat.act('groom', rnd(3, 5));
  else if (r < .66) { cat.act('stretch'); cat.q = ['sit']; }
  else if (r < .74) cat.act('wiggle', rnd(1.5, 2.5));
  else if (r < .80) { cat.act('swat'); }
  else if (r < .85) { cat.act('jump'); }
  else if (r < .90) { cat.act('reach', rnd(2, 3)); }
  else { const [a, b] = cat.limit(); const t = rnd(a, b); cat.target = t; cat.run = Math.random() < .25; cat.play(cat.run ? 'run' : 'walk'); }
}

let prev = performance.now();
function frame(now) {
  const dt = Math.min(.1, (now - prev) / 1000); prev = now;
  if (meta) update(dt);
  draw();
  requestAnimationFrame(frame);
}
function update(dt) {
  const an = meta.anims[cat.anim];
  // кадри
  cat.ft += dt * an.fps; let ended = false;
  while (cat.ft >= 1) { cat.ft -= 1; cat.f++; if (cat.f >= an.frames) { if (an.loop) cat.f = 0; else { cat.f = an.frames - 1; ended = true; } } }
  // ходьба
  if (cat.target !== null) {
    const [lo, hi] = cat.limit(); cat.target = Math.min(hi, Math.max(lo, cat.target));
    const dx = cat.target - cat.x, dir = Math.sign(dx);
    if (Math.abs(dx) < 3) {
      cat.target = null;
      if (cat.q.length) { const n = cat.q.shift(); cat.play(n); cat.sleeping = n === 'sleep'; } else plan();
      return;
    }
    cat.face = dir;
    cat.x += dir * an.stride * an.fps / an.frames * S * dt;   // стільки, скільки пройшли лапи
    return;
  }
  if (cat.sleeping && cat.anim === 'sleep') { if (hovering) wake(); return; }
  if (ended) { if (cat.q.length) { const n = cat.q.shift(); cat.play(n); cat.sleeping = n === 'sleep'; } else plan(); return; }
  if (an.loop && cat.timer > 0) { cat.timer -= dt; if (cat.timer <= 0) plan(); }
  // острівець звузився — кота не лишаємо за краєм
  const [lo, hi] = cat.limit(); if (cat.x < lo || cat.x > hi) { cat.target = Math.min(hi, Math.max(lo, 260)); cat.play('walk'); }
}
function draw() {
  ctx.clearRect(0, 0, cvs.width, cvs.height);
  const z = $('#zzz'); z.classList.toggle('on', cat.anim === 'sleep'); z.style.left = (cat.x + 18) + 'px';
  if (!meta || !sheet.complete) return;
  const an = meta.anims[cat.anim], w = meta.w * S, h = meta.h * S;
  const dx = cat.x - meta.gx * S, dy = GROUND - meta.gy * S;
  ctx.save();
  if (cat.face < 0) { ctx.translate(cat.x, 0); ctx.scale(-1, 1); ctx.translate(-cat.x, 0); }
  ctx.drawImage(sheet, cat.f * meta.w, an.row * meta.h, meta.w, meta.h, Math.round(dx), Math.round(dy), w, h);
  ctx.restore();
}
requestAnimationFrame(frame);
setTimeout(plan, 800);
// Привітання при запуску: острівець сам розкривається на кілька секунд, щоб було видно, що програма живе
setTimeout(() => { hint.textContent = 'Привіт! Я тут 🐈'; setOpen(true); setTimeout(() => { if (!hovering) setOpen(false); }, 3500); setTimeout(() => { if (hint.textContent.startsWith('Привіт')) hint.textContent = ''; }, 4200); }, 1200);
window.__cat = cat; window.__poke = poke;   // для перевірки

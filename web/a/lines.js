'use strict';
// Sculptures drawn in horizontal lines: thick where the light falls. On light blocks the ink draws the shade instead.
const calm = matchMedia('(prefers-reduced-motion: reduce)');
const load = async src => {
  const i = new Image();
  i.src = src;
  await i.decode();
  const c = document.createElement('canvas');
  c.width = i.width; c.height = i.height;
  const x = c.getContext('2d', {willReadFrequently: true});
  x.drawImage(i, 0, 0);
  const d = x.getImageData(0, 0, c.width, c.height).data, v = new Float32Array(c.width * c.height);
  for (let n = 0; n < v.length; n++) v[n] = d[n * 4 + 1] / 255;
  return {w: c.width, h: c.height, v};
};

class Lines {
  /** o: src, ink, pitch, zoom, at [x, y] in the picture, put [x, y] in the block, shade, eyes {lid, iris: [[x, y, r]]} */
  constructor(canvas, o) {
    this.c = canvas; this.o = {pitch: 6, zoom: 1, at: [.5, .5], put: [.5, .5], ...o};
    this.look = [0, 0]; this.goal = [0, 0]; this.shut = 0; this.shown = false; this.going = false;
    this.ready = Promise.all([load(o.src), o.eyes && load(o.eyes.lid)]).then(([a, b]) => { this.a = a; this.lid = b; this.fit(); });
    new ResizeObserver(() => this.fit()).observe(canvas.parentElement);
    if (o.eyes) {
      addEventListener('pointermove', e => {
        const r = this.c.getBoundingClientRect();
        if (!r.width) return;
        this.goal = [Math.max(-1, Math.min(1, (e.clientX - r.left - r.width / 2) / r.width * 1.6)), Math.max(-1, Math.min(1, (e.clientY - r.top - r.height / 2) / r.height * 1.6))];
        this.go();
      });
      const blink = () => { if (!calm.matches && !document.hidden) { this.blinkAt = performance.now(); this.go(); } setTimeout(blink, 3500 + Math.random() * 5000); };
      setTimeout(blink, 2500);
    }
  }
  fit() {
    const r = this.c.parentElement.getBoundingClientRect(), d = devicePixelRatio || 1;
    if (!this.a || !r.width || !r.height) return;
    this.w = r.width; this.h = r.height;
    this.c.width = Math.round(r.width * d); this.c.height = Math.round(r.height * d);
    this.c.getContext('2d').setTransform(d, 0, 0, d, 0, 0);
    this.draw();
  }
  go() {
    if (this.going || !this.a || !this.c.offsetParent) return;
    this.going = true;
    requestAnimationFrame(this.step);
  }
  step = now => {
    this.going = false;
    let more = false;
    for (const i of [0, 1]) {
      const gap = this.goal[i] - this.look[i];
      this.look[i] += calm.matches ? gap : gap * .18;
      if (Math.abs(gap) > .01) more = true;
    }
    const t = (now - (this.blinkAt ?? -1e9)) / 260;
    this.shut = t >= 0 && t < 1 ? Math.sin(t * Math.PI) : 0;
    if (t < 1) more = true;
    this.draw();
    if (more) this.go();
  };
  draw() {
    const {a, o, w, h} = this, {pitch} = o, step = pitch * .6, x = this.c.getContext('2d');
    const k = Math.max(w / a.w, h / a.h) * o.zoom, left = w * o.put[0] - a.w * k * o.at[0], top = h * o.put[1] - a.h * k * o.at[1];
    const n = Math.ceil(w / step) + 1, half = new Float32Array(n), reach = step / k / 2;
    x.clearRect(0, 0, w, h);
    x.fillStyle = o.ink;
    x.beginPath();
    for (let y = pitch / 2; y < h + pitch; y += pitch) {
      const sy = (y - top) / k;
      for (let i = 0; i < n; i++) {
        const sx = (i * step - left) / k;
        half[i] = Math.max(.03, this.light(sx - reach / 2, sy, reach)) * pitch * .46;
      }
      x.moveTo(0, y - half[0]);
      for (let i = 1; i < n; i++) x.lineTo(i * step, y - half[i]);
      for (let i = n - 1; i >= 0; i--) x.lineTo(i * step, y + half[i]);
      x.closePath();
    }
    x.fill();
  }
  light(x, y, reach) {
    const {a, o} = this;
    let sum = 0;
    for (const dy of [-reach / 2, reach / 2]) for (const dx of [0, reach]) {
      const i = Math.round(x + dx), j = Math.round(y + dy);
      if (i < 0 || j < 0 || i >= a.w || j >= a.h) continue;
      const at = j * a.w + i;
      let v = a.v[at];
      if (this.lid && this.lid.v[at] > .4) v = this.eye(i, j, v);
      sum += o.shade ? (v < .04 ? 0 : (1 - v ** .8) * .92 + .03) : v;
    }
    return sum / 4;
  }
  /** The stone eyes get a pupil that looks around, and a lid. */
  eye(i, j, v) {
    const {a, o, look, shut} = this;
    for (const [cx, cy, r] of o.eyes.iris) {
      const ex = cx * a.w, ey = cy * a.h, R = r * a.w;
      if (Math.abs(i - ex) > R * 3.2) continue;
      if (shut > 0 && j < ey - R * 1.3 + shut * R * 2.6) return .66;
      const d = Math.hypot(i - ex - look[0] * R * 1.1, j - ey - look[1] * R * .5) / R;
      return d < .42 ? .05 : d < 1 ? .42 : Math.min(1, v * 1.15 + .12);
    }
    return v;
  }
}

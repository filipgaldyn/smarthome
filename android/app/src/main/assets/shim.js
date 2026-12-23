// Udaje navigator.bluetooth na bazie natywnego Bluetooth Androida, dzięki czemu index.html jest wspólny ze stroną.
(() => {
  const N = window.KlimatNative, wait = new Map(), devs = new Map(); let seq = 0;
  const call = (m, ...a) => new Promise((ok, no) => {
    const id = ++seq, to = m === 'pick' || m === 'locate' ? 0 : setTimeout(() => { if (wait.delete(id)) no(new Error('czujnik nie odpowiada.')); }, 38000);
    wait.set(id, { ok, no, to }); N.call(id, m, JSON.stringify(a));
  });
  const view = hex => new DataView(Uint8Array.from(hex.match(/../g) || [], x => parseInt(x, 16)).buffer);
  const hexOf = v => { const u = v.buffer ? new Uint8Array(v.buffer, v.byteOffset, v.byteLength) : new Uint8Array(v); return [...u].map(b => b.toString(16).padStart(2, '0')).join(''); };
  class Char extends EventTarget {
    constructor(d, uuid) { super(); this.d = d; this.uuid = uuid; }
    async readValue() { return this.value = view(await this.d.op('read', this.uuid)); }
    async writeValueWithResponse(v) { await this.d.op('write', this.uuid, hexOf(v)); }
    async startNotifications() { await this.d.op('notify', this.uuid, true); return this; }
    async stopNotifications() { await this.d.op('notify', this.uuid, false); return this; }
  }
  class Dev extends EventTarget {
    constructor(id) {
      super(); this.id = id; this.name = 'LYWSD03MMC'; this.q = Promise.resolve(); this.chars = new Map(); const d = this;
      this.gatt = { device: d, connected: false,
        async connect() { if (this.connected) return this; await d.op('connect'); d.chars.clear(); this.connected = true; return this; },
        disconnect() { N.call(0, 'disconnect', JSON.stringify([d.id])); d.lost(); },
        async getPrimaryService() { if (!this.connected) throw new Error('brak połączenia.');
          return { device: d, getCharacteristic: async u => { if (!d.chars.has(u)) d.chars.set(u, new Char(d, u)); return d.chars.get(u); } }; } };
    }
    op(m, ...a) { const p = this.q.then(() => call(m, this.id, ...a)); this.q = p.catch(() => {}); return p; } // Android robi jedną operację naraz
    lost() { if (!this.gatt.connected) return; this.gatt.connected = false; this.dispatchEvent(new Event('gattserverdisconnected')); }
  }
  window.klimatLocate = () => call('locate');
  const dev = id => { if (!devs.has(id)) devs.set(id, new Dev(id)); return devs.get(id); };
  window.__n = {
    res(id, good, v) { const w = wait.get(id); if (!w) return; wait.delete(id); clearTimeout(w.to); good ? w.ok(v) : w.no(v === 'cancel' ? new DOMException('', 'NotFoundError') : new Error(v)); },
    lost(id) { dev(id).lost(); },
    value(id, uuid, hex) { const c = dev(id).chars.get(uuid); if (c) { c.value = view(hex); c.dispatchEvent(new Event('characteristicvaluechanged')); } }
  };
  Object.defineProperty(navigator, 'bluetooth', { configurable: true, value: {
    requestDevice: async () => dev(await call('pick')),
    getDevices: async () => { try { return JSON.parse(localStorage.getItem('klimat.sensors') || '[]').filter(s => /^([0-9A-F]{2}:){5}[0-9A-F]{2}$/.test(s.dev)).map(s => dev(s.dev)); } catch { return []; } } } });
  Object.defineProperty(navigator, 'wakeLock', { configurable: true, value: { request: async () => { N.screen(true); return { release: async () => N.screen(false) }; } } });
})();

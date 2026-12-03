/* NOVA — Nada bicara alami & belajar gaya bicara pengguna (semua offline, disimpan di HP) */
window.NovaVoice = (() => {
  // ---------- Angka → kata (Bahasa Indonesia) ----------
  const SAT = ['nol', 'satu', 'dua', 'tiga', 'empat', 'lima', 'enam', 'tujuh', 'delapan', 'sembilan', 'sepuluh', 'sebelas'];
  function terbilang(n) {
    n = Math.floor(Math.abs(n));
    if (n < 12) return SAT[n];
    if (n < 20) return SAT[n - 10] + ' belas';
    if (n < 100) return SAT[Math.floor(n / 10)] + ' puluh' + (n % 10 ? ' ' + SAT[n % 10] : '');
    if (n < 200) return 'seratus' + (n % 100 ? ' ' + terbilang(n % 100) : '');
    if (n < 1000) return SAT[Math.floor(n / 100)] + ' ratus' + (n % 100 ? ' ' + terbilang(n % 100) : '');
    if (n < 2000) return 'seribu' + (n % 1000 ? ' ' + terbilang(n % 1000) : '');
    const units = [[1e12, 'triliun'], [1e9, 'miliar'], [1e6, 'juta'], [1e3, 'ribu']];
    for (const [u, w] of units) if (n >= u) {
      const head = Math.floor(n / u), rest = n % u;
      return terbilang(head) + ' ' + w + (rest ? ' ' + terbilang(rest) : '');
    }
    return String(n);
  }
  function numWord(str) {
    // 1.250.000 (ribuan) atau 3,75 (desimal)
    let s = str;
    if (/^\d{1,3}(\.\d{3})+$/.test(s)) s = s.replace(/\./g, '');
    const [i, d] = s.split(',');
    if (i.length > 15) return str;
    let out = terbilang(+i);
    if (d) out += ' koma ' + d.split('').map(c => SAT[+c]).join(' ');
    return out;
  }

  const ABBR = [
    [/\byg\b/gi, 'yang'], [/\btdk\b/gi, 'tidak'], [/\bdgn\b/gi, 'dengan'], [/\bdll\.?/gi, 'dan lain-lain'],
    [/\bdsb\.?/gi, 'dan sebagainya'], [/\bmis\.\s?/gi, 'misalnya '], [/\bkm\/jam\b/gi, 'kilometer per jam'],
    [/\bkm\/h\b/gi, 'kilometer per jam'], [/\bm\/s\b/gi, 'meter per detik'], [/(\d)\s?°C\b/g, '$1 derajat Celsius'],
    [/(\d)\s?km\b/g, '$1 kilometer'], [/(\d)\s?kg\b/g, '$1 kilogram'], [/(\d)\s?cm\b/g, '$1 sentimeter'],
    [/(\d)\s?mm\b/g, '$1 milimeter'], [/(\d)\s?m\b/g, '$1 meter'], [/(\d)\s?%/g, '$1 persen'],
    [/\bSAW\b/g, 'shallallahu alaihi wasallam'], [/\bSWT\b/g, 'subhanahu wa taala'], [/\bAS\b(?=[.,\s])/g, 'alaihissalam'],
    [/\bRA\b(?=[.,\s])/g, 'radhiyallahu anhu'], [/\bQS\.?\s?/g, 'Quran surah '], [/\bHR\.?\s/g, 'hadis riwayat '],
  ];

  function normalize(text) {
    let t = String(text)
      .replace(/<[^>]+>/g, ' ')
      .replace(/[*_#`>~|]/g, '')
      .replace(/https?:\/\/\S+/g, 'tautan')
      .replace(/[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}]/gu, '')
      .replace(/\s*\n+\s*/g, '. ');
    for (const [re, w] of ABBR) t = t.replace(re, w);
    t = t.replace(/\bRp\.?\s?(\d[\d.,]*)/gi, (_, n) => numWord(n.replace(/[.,]$/, '')) + ' rupiah');
    t = t.replace(/\b(\d{1,2})[.:](\d{2})\b(?!\d)/g, (m, h, mm) => +h < 24 && +mm < 60
      ? `${terbilang(+h)}${+mm ? ' lewat ' + terbilang(+mm) : ''}` : m);
    t = t.replace(/\b\d{1,3}(?:\.\d{3})+(?:,\d+)?\b|\b\d+(?:,\d+)?\b/g, m => (m.length <= 16 ? numWord(m) : m));
    t = t.replace(/\s+([.,!?])/g, '$1').replace(/([.!?]){2,}/g, '$1').replace(/\s{2,}/g, ' ').trim();
    return t;
  }

  // ---------- Kalimat → segmen dengan intonasi ----------
  function segments(text, style) {
    const base = style && style.rate ? style.rate : 1.0;
    const sents = (normalize(text).match(/[^.!?]+[.!?]?/g) || [text]).map(s => s.trim()).filter(Boolean);
    return sents.map((t, i) => {
      const q = /\?$/.test(t), ex = /!$/.test(t), last = i === sents.length - 1;
      let p = 0.92, r = base;
      if (i === 0) r -= 0.03;                                 // pembuka sedikit lebih tenang
      if (q) p += 0.07;                                       // pertanyaan naik
      if (ex) { p += 0.04; r += 0.03; }
      if (t.length > 140) r += 0.04;                          // kalimat panjang sedikit dipercepat
      if (/^(baik|tentu|siap|oke|maaf)\b/i.test(t)) p += 0.03; // sapaan ramah
      p += (i % 2 ? -0.015 : 0.015);                          // variasi halus agar tidak datar
      return { t, p: +p.toFixed(3), r: +Math.max(0.8, Math.min(1.25, r)).toFixed(3), s: last ? 0 : (q ? 260 : t.length > 90 ? 330 : 220) };
    });
  }

  // ---------- Belajar gaya bicara pengguna ----------
  const KEY = 'nova_style';
  const load = () => { try { return JSON.parse(localStorage.getItem(KEY)) || {}; } catch (e) { return {}; } };
  let st = Object.assign({ n: 0, casual: 0, formal: 0, words: 0, wps: 0, terms: {}, rate: 1.0 }, load());
  const save = () => { try { localStorage.setItem(KEY, JSON.stringify(st)); } catch (e) {} };
  const CASUAL = /\b(gue|gw|lo|lu|elo|bro|sis|gan|aja|banget|nggak|gak|ga|udah|kayak|gimana|dong|sih|deh|nih|yuk|wkwk|mantap|santuy|bang|cuy)\b/gi;
  const FORMAL = /\b(saya|anda|mohon|terima kasih|bapak|ibu|silakan|apakah|bagaimana|tolong|harap)\b/gi;

  function learn(text, durationMs) {
    const t = String(text || '').toLowerCase();
    const words = t.split(/\s+/).filter(Boolean);
    if (words.length < 2) return;
    st.n++;
    st.words += words.length;
    st.casual += (t.match(CASUAL) || []).length;
    st.formal += (t.match(FORMAL) || []).length;
    for (const w of t.match(CASUAL) || []) st.terms[w] = (st.terms[w] || 0) + 1;
    if (durationMs > 800 && words.length >= 3) {
      const wps = words.length / (durationMs / 1000);
      if (wps > 0.8 && wps < 5) st.wps = st.wps ? st.wps * 0.85 + wps * 0.15 : wps;
      // Ikuti tempo pengguna dengan lembut: rata-rata orang ±2,3 kata/detik
      if (st.wps) st.rate = +Math.max(0.9, Math.min(1.12, 1 + (st.wps - 2.3) * 0.08)).toFixed(3);
    }
    save();
  }

  function profile() {
    if (st.n < 3) return null;
    const casual = st.casual / st.n, formal = st.formal / st.n;
    const avg = st.words / st.n;
    const fav = Object.entries(st.terms).sort((a, b) => b[1] - a[1]).slice(0, 4).map(x => x[0]);
    return {
      tone: casual > formal * 1.3 && casual > 0.3 ? 'santai' : formal > casual ? 'sopan-formal' : 'netral',
      brief: avg < 7, fav, rate: st.rate, wps: st.wps ? +st.wps.toFixed(2) : null, samples: st.n,
    };
  }

  function promptHint() {
    const p = profile();
    if (!p) return '';
    const parts = [];
    if (p.tone === 'santai') parts.push(`Pengguna berbicara santai${p.fav.length ? ' (sering memakai kata: ' + p.fav.join(', ') + ')' : ''}; balas dengan hangat dan luwes, boleh sedikit santai tetapi tetap sopan`);
    else if (p.tone === 'sopan-formal') parts.push('Pengguna berbicara sopan dan formal; balas dengan bahasa yang santun dan rapi');
    if (p.brief) parts.push('pengguna suka kalimat singkat, jadi jawab ringkas');
    return parts.length ? 'Gaya pengguna: ' + parts.join('; ') + '.' : '';
  }

  function reset() { st = { n: 0, casual: 0, formal: 0, words: 0, wps: 0, terms: {}, rate: 1.0 }; save(); }

  return { normalize, segments, learn, profile, promptHint, reset, style: () => st, _terbilang: terbilang };
})();

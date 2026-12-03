/* NOVA — Basis Pengetahuan (offline)
 * Dokumen pengguna dipecah menjadi potongan teks, lalu dicari dengan BM25.
 * Potongan yang paling relevan diberikan ke AI sebagai referensi (RAG).
 * Mendukung: .txt .md .csv .json .html .pdf .docx — Bahasa Indonesia, Inggris, Arab.
 */
window.KB = (() => {
  const NA = window.Android || null;
  const CATS = { umum: 'Umum', logika: 'Logika & Matematika', sains: 'Sains & Teknik', islam: 'Agama Islam' };
  const MAX_FILE = 30 * 1024 * 1024;
  const MAX_CHARS = 2_000_000;
  const CHUNK = 850;

  const STOP = new Set(('yang dan di ke dari ini itu untuk dengan pada adalah dalam tidak akan atau juga ada oleh sebagai karena ' +
    'saya aku kamu anda apa apakah bagaimana kenapa mengapa siapa kapan dimana mana berapa jelaskan tolong bisa dapat harus ' +
    'sudah belum lagi saja hanya sangat lebih para kita kami mereka dia ia nya pun lah kah tentang seperti jika bila maka agar ' +
    'supaya secara tersebut oleh antara setiap semua beberapa banyak the of and to in is a an are for on with as by be this that').split(' '));

  // ---------- Teks → token ----------
  function norm(t) {
    return String(t).normalize('NFKD').replace(/\p{M}/gu, '').toLowerCase()
      .replace(/[ـ]/g, '')                       // tatwil Arab
      .replace(/[أإآٱ]/g, 'ا').replace(/ى/g, 'ي').replace(/ة/g, 'ه');
  }
  function stem(w) {
    if (/^[a-z]+$/.test(w)) {
      w = w.replace(/(nya|lah|kah|pun|tah)$/, '');
      if (w.length > 6) w = w.replace(/(kan|an)$/, '');
      if (w.length > 6) w = w.replace(/^(meng|meny|mem|men|me|peng|peny|pem|pen|pe|di|ber|be|ter|ke|se)/, '');
    }
    return w;
  }
  function tokens(t) {
    const out = [];
    for (const raw of norm(t).match(/[\p{L}\p{N}]+/gu) || []) {
      if (raw.length < 2 || STOP.has(raw)) continue;
      const w = stem(raw);
      if (w.length >= 2) out.push(w);
    }
    return out;
  }

  // ---------- Pemecahan dokumen ----------
  function chunkText(text) {
    text = text.replace(/\r/g, '').replace(/[ \t]+/g, ' ').replace(/\n{3,}/g, '\n\n').trim();
    const paras = text.split(/\n\s*\n/);
    const chunks = [];
    let cur = '';
    const push = () => { const c = cur.trim(); if (c.length > 20) chunks.push(c); cur = ''; };
    for (let p of paras) {
      p = p.trim();
      if (!p) continue;
      if (p.length > CHUNK * 1.4) {
        const sents = p.match(/[^.!?。؟\n]+[.!?。؟]*\s*/g) || [p];
        for (const s of sents) {
          if ((cur + s).length > CHUNK && cur) {
            const tail = cur.split(/(?<=[.!?؟])\s+/).slice(-1)[0] || '';
            push();
            cur = tail.length < 200 ? tail + ' ' : '';
          }
          cur += s;
        }
      } else {
        if ((cur + '\n' + p).length > CHUNK && cur) push();
        cur += (cur ? '\n' : '') + p;
      }
    }
    push();
    return chunks;
  }

  // ---------- Pembaca berkas ----------
  const loaded = {};
  function loadScript(src) {
    if (loaded[src]) return loaded[src];
    loaded[src] = new Promise((res, rej) => {
      const s = document.createElement('script');
      s.src = src; s.onload = res; s.onerror = () => rej(new Error('gagal memuat ' + src));
      document.head.appendChild(s);
    });
    return loaded[src];
  }
  async function readPdf(file, progress) {
    await loadScript('lib/pdf.worker.min.js');               // dijalankan di thread utama (tanpa Web Worker)
    await loadScript('lib/pdf.min.js');
    const lib = window.pdfjsLib;
    lib.GlobalWorkerOptions.workerSrc = 'lib/pdf.worker.min.js';
    const pdf = await lib.getDocument({ data: new Uint8Array(await file.arrayBuffer()), isEvalSupported: false }).promise;
    let out = '';
    for (let i = 1; i <= pdf.numPages; i++) {
      const page = await pdf.getPage(i);
      const tc = await page.getTextContent();
      let line = '';
      for (const it of tc.items) { line += it.str; line += it.hasEOL ? '\n' : ' '; }
      out += line.replace(/[ ]{2,}/g, ' ') + '\n\n';
      if (progress) progress(`Membaca halaman ${i} dari ${pdf.numPages}…`);
      if (out.length > MAX_CHARS) break;
    }
    if (out.replace(/\s/g, '').length < 30) throw new Error('PDF ini berupa gambar/scan, teksnya tidak bisa dibaca');
    return out;
  }
  async function readDocx(file) {
    await loadScript('lib/jszip.min.js');
    const zip = await window.JSZip.loadAsync(new Uint8Array(await file.arrayBuffer()));
    const xml = await zip.file('word/document.xml').async('string');
    const doc = new DOMParser().parseFromString(xml, 'application/xml');
    const W = 'http://schemas.openxmlformats.org/wordprocessingml/2006/main';
    const paras = [...doc.getElementsByTagNameNS(W, 'p')].map(p =>
      [...p.getElementsByTagNameNS(W, 't')].map(t => t.textContent).join(''));
    return paras.join('\n\n');
  }
  async function readHtml(file) {
    const d = new DOMParser().parseFromString(await file.text(), 'text/html');
    d.querySelectorAll('script,style,noscript').forEach(n => n.remove());
    return (d.body ? d.body.innerText || d.body.textContent : '') || '';
  }
  async function readFile(file, progress) {
    if (file.size > MAX_FILE) throw new Error('berkas lebih dari 30 MB');
    const n = file.name.toLowerCase();
    if (n.endsWith('.pdf')) return readPdf(file, progress);
    if (n.endsWith('.docx')) return readDocx(file);
    if (n.endsWith('.html') || n.endsWith('.htm')) return readHtml(file);
    if (/\.(txt|md|csv|json|tsv|xml|log)$/.test(n) || (file.type || '').startsWith('text/')) return file.text();
    if (n.endsWith('.doc')) throw new Error('format .doc lama belum didukung, simpan ulang sebagai .docx atau PDF');
    throw new Error('format belum didukung (gunakan PDF, DOCX, TXT, MD, CSV, JSON, atau HTML)');
  }

  // ---------- Penyimpanan ----------
  const mem = {};                         // fallback jika bukan APK
  const store = {
    list() { if (NA && NA.kbList) { try { return JSON.parse(NA.kbList()); } catch (e) { return []; } } return Object.keys(mem); },
    read(n) { return NA && NA.kbRead ? NA.kbRead(n) : (mem[n] || ''); },
    save(n, j) { if (NA && NA.kbSave) return NA.kbSave(n, j); mem[n] = j; return true; },
    del(n) { if (NA && NA.kbDelete) return NA.kbDelete(n); delete mem[n]; return true; },
  };

  // ---------- Indeks BM25 ----------
  let docs = [];      // {id, name, cat, added, chars, chunks}
  let idx = [];       // {d, i, tf: Map, len}
  let df = new Map(), avg = 1;
  function rebuild() {
    idx = []; df = new Map();
    for (const d of docs) d.chunks.forEach((c, i) => {
      const tf = new Map();
      const toks = tokens(d.name.replace(/\.[a-z0-9]+$/i, '') + ' ' + c);
      for (const t of toks) tf.set(t, (tf.get(t) || 0) + 1);
      for (const t of tf.keys()) df.set(t, (df.get(t) || 0) + 1);
      idx.push({ d, i, tf, len: toks.length || 1 });
    });
    avg = idx.reduce((a, x) => a + x.len, 0) / (idx.length || 1);
  }
  function load() {
    docs = [];
    for (const n of store.list()) {
      try { const d = JSON.parse(store.read(n)); if (d && Array.isArray(d.chunks)) docs.push(d); } catch (e) {}
    }
    docs.sort((a, b) => b.added - a.added);
    rebuild();
  }

  function search(q, k = 3, minRel = 0.35) {
    if (!idx.length) return [];
    const qt = [...new Set(tokens(q))];
    if (!qt.length) return [];
    const N = idx.length, k1 = 1.4, b = 0.75;
    const scored = [];
    for (const x of idx) {
      let s = 0, hit = 0;
      for (const t of qt) {
        const f = x.tf.get(t);
        if (!f) continue;
        hit++;
        const n = df.get(t) || 0;
        const idf = Math.log(1 + (N - n + 0.5) / (n + 0.5));
        s += idf * (f * (k1 + 1)) / (f + k1 * (1 - b + b * x.len / avg));
      }
      const need = qt.length <= 2 ? 1 : Math.ceil(qt.length * 0.5);
      if (hit >= need) scored.push({ x, s: s * (0.6 + 0.4 * hit / qt.length) });
    }
    scored.sort((a, b) => b.s - a.s);
    if (!scored.length) return [];
    const top = scored[0].s;
    return scored.filter(r => r.s >= top * minRel).slice(0, k)
      .map(r => ({ name: r.x.d.name, cat: r.x.d.cat, text: r.x.d.chunks[r.x.i], score: +r.s.toFixed(2) }));
  }

  async function addFile(file, cat, progress) {
    progress && progress(`Membaca ${file.name}…`);
    let text = await readFile(file, progress);
    text = String(text || '').slice(0, MAX_CHARS);
    const chunks = chunkText(text);
    if (!chunks.length) throw new Error('tidak ada teks yang bisa dibaca');
    const id = 'd' + Date.now().toString(36) + Math.random().toString(36).slice(2, 6);
    const doc = { id, name: file.name, cat: CATS[cat] ? cat : 'umum', added: Date.now(), chars: text.length, chunks };
    if (!store.save(id + '.json', JSON.stringify(doc))) throw new Error('gagal menyimpan (penyimpanan penuh?)');
    docs.unshift(doc);
    rebuild();
    return doc;
  }

  function addNote(text, cat = 'umum') {
    text = String(text).trim();
    if (!text) return null;
    let doc = docs.find(d => d.id === 'catatan');
    if (!doc) { doc = { id: 'catatan', name: 'Catatan dari percakapan', cat, added: Date.now(), chars: 0, chunks: [] }; docs.unshift(doc); }
    const stamp = new Date().toLocaleDateString('id-ID', { day: 'numeric', month: 'long', year: 'numeric' });
    doc.chunks.push(`${text} (dicatat ${stamp})`);
    doc.chars += text.length;
    store.save('catatan.json', JSON.stringify(doc));
    rebuild();
    return doc;
  }

  function remove(id) {
    store.del(id + '.json');
    docs = docs.filter(d => d.id !== id);
    rebuild();
  }

  function stats() {
    return { docs: docs.length, chunks: idx.length, chars: docs.reduce((a, d) => a + d.chars, 0) };
  }

  load();
  return { CATS, addFile, addNote, remove, search, stats, list: () => docs.slice(), reload: load, _chunk: chunkText, _tokens: tokens };
})();

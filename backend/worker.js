/**
 * NOVA Backend — Cloudflare Worker
 * Menghubungkan aplikasi NOVA ke OpenAI (percakapan) dan ElevenLabs (suara).
 * API key HANYA disimpan sebagai Secret di Cloudflare, tidak pernah di APK.
 *
 * Secret / variabel (Cloudflare → Worker → Settings → Variables and Secrets):
 *   OPENAI_API_KEY      (Secret, wajib)
 *   ELEVENLABS_API_KEY  (Secret, wajib untuk suara premium)
 *   APP_KEY             (Secret, disarankan) kunci sederhana agar hanya aplikasi Anda yang bisa memakai backend
 *   OPENAI_MODEL        (opsional) default: gpt-5.6-luna
 *   ELEVENLABS_VOICE_ID (opsional) default: 2iDFkWhzZij4MDCakenJ (Paul — deep, warm, British)
 *   ELEVENLABS_MODEL    (opsional) default: eleven_multilingual_v2
 *
 * Endpoint:
 *   GET  /health  → status konfigurasi (tanpa membocorkan key)
 *   POST /chat    → { messages:[{role,content}], user?, context?, knowledge?, rules? } → { reply }
 *   POST /tts     → { text, voice_id? } → audio/mpeg
 *   POST /voice/clone (multipart: name, consent=yes, files) → { voice_id }  — hanya suara sendiri / berizin
 */

const DEFAULTS = {
  OPENAI_MODEL: "gpt-5.6-luna",
  ELEVENLABS_VOICE_ID: "2iDFkWhzZij4MDCakenJ",
  ELEVENLABS_MODEL: "eleven_multilingual_v2",
};

const MAX_MESSAGES = 16;       // riwayat yang dikirim ke model
const MAX_MSG_CHARS = 2000;    // panjang maksimum per pesan
const MAX_TTS_CHARS = 600;     // batasi biaya suara per respons
const RATE_LIMIT = 40;         // permintaan per menit per IP (perkiraan, per instance)

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, X-Nova-Key",
  "Access-Control-Max-Age": "86400",
};

function systemPrompt(name, user, context, knowledge, rules) {
  return [
    `Anda adalah ${name}, asisten AI pribadi yang tenang, cerdas, dan elegan, terinspirasi dari asisten AI dalam film fiksi ilmiah.`,
    `Anda berbicara dalam Bahasa Indonesia yang baik, natural, dan sopan. Panggil pengguna "${user}".`,
    "Gaya: profesional, hangat, sedikit formal, tenang; tidak berlebihan secara emosi; sesekali humor halus.",
    "Jawaban Anda akan DIUCAPKAN dengan suara, jadi:",
    "- Untuk percakapan sederhana, jawab 1–2 kalimat saja.",
    "- Untuk pertanyaan yang butuh penjelasan, maksimal sekitar 5 kalimat, langsung ke inti.",
    "- Jangan memakai markdown, daftar berbutir, emoji, tabel, atau URL panjang.",
    "- Tulis angka dan satuan agar enak diucapkan.",
    "Jika tidak yakin atau informasi bisa sudah berubah (berita, harga, cuaca), katakan terus terang dan sarankan pengguna mengecek, misalnya dengan perintah 'cari ...'.",
    "Anda tidak bisa mengendalikan HP secara langsung dari percakapan ini; perintah seperti 'buka WhatsApp', 'nyalakan senter', 'alarm jam 5' ditangani aplikasi. Jika pengguna meminta hal semacam itu, sarankan kalimat perintah yang tepat.",
    context ? `Konteks perangkat saat ini: ${context}` : "",
    rules ? rules : "",
    knowledge ? `REFERENSI dari dokumen milik pengguna (gunakan bila relevan, sebutkan nama dokumennya):\n${knowledge}` : "",
  ].filter(Boolean).join("\n");
}

function json(data, status = 200, extra = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...CORS, ...extra },
  });
}

function err(status, code, message) {
  return json({ error: { code, message } }, status);
}

const hits = new Map();
function rateLimited(ip) {
  const now = Date.now();
  const w = hits.get(ip) || { t: now, n: 0 };
  if (now - w.t > 60000) { w.t = now; w.n = 0; }
  w.n++;
  hits.set(ip, w);
  if (hits.size > 5000) hits.clear();
  return w.n > RATE_LIMIT;
}

function cleanMessages(raw) {
  if (!Array.isArray(raw)) return null;
  const out = [];
  for (const m of raw.slice(-MAX_MESSAGES)) {
    if (!m || (m.role !== "user" && m.role !== "assistant")) continue;
    const content = String(m.content || "").slice(0, MAX_MSG_CHARS).trim();
    if (content) out.push({ role: m.role, content });
  }
  return out.length && out[out.length - 1].role === "user" ? out : null;
}

async function fetchWithTimeout(url, init, ms) {
  const ctrl = new AbortController();
  const t = setTimeout(() => ctrl.abort(), ms);
  try {
    return await fetch(url, { ...init, signal: ctrl.signal });
  } finally {
    clearTimeout(t);
  }
}

function stripForSpeech(s) {
  return String(s)
    .replace(/```[\s\S]*?```/g, " ")
    .replace(/[*_#>`~|]/g, "")
    .replace(/\[(.*?)\]\((.*?)\)/g, "$1")
    .replace(/\s+/g, " ")
    .trim();
}

async function handleChat(body, env) {
  if (!env.OPENAI_API_KEY) return err(503, "no_openai_key", "OPENAI_API_KEY belum diatur di backend.");
  const messages = cleanMessages(body.messages);
  if (!messages) return err(400, "bad_messages", "Format pesan tidak valid.");
  const name = String(body.name || "NOVA").slice(0, 30);
  const user = String(body.user || "Anda").slice(0, 40);
  const context = String(body.context || "").slice(0, 400);
  const knowledge = String(body.knowledge || "").slice(0, 8000);
  const rules = String(body.rules || "").slice(0, 800);
  const model = env.OPENAI_MODEL || DEFAULTS.OPENAI_MODEL;

  const base = {
    model,
    messages: [{ role: "system", content: systemPrompt(name, user, context, knowledge, rules) }, ...messages],
  };
  // Parameter opsional; jika model menolak, ulangi tanpa parameter ini.
  const attempts = [
    { ...base, max_completion_tokens: 700, reasoning_effort: "low" },
    { ...base, max_completion_tokens: 700 },
    base,
  ];

  let last = null;
  for (const payload of attempts) {
    let r;
    try {
      r = await fetchWithTimeout("https://api.openai.com/v1/chat/completions", {
        method: "POST",
        headers: { Authorization: `Bearer ${env.OPENAI_API_KEY}`, "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      }, 30000);
    } catch (e) {
      return err(504, "openai_timeout", "Layanan AI tidak merespons tepat waktu.");
    }
    if (r.ok) {
      const data = await r.json();
      const reply = stripForSpeech(data?.choices?.[0]?.message?.content || "");
      if (!reply) return err(502, "empty_reply", "AI tidak memberi jawaban.");
      return json({ reply, model });
    }
    last = r;
    if (r.status !== 400) break; // hanya ulangi untuk parameter yang tidak didukung
  }
  const status = last ? last.status : 502;
  const map = {
    401: ["openai_auth", "API key OpenAI tidak valid."],
    404: ["openai_model", `Model ${model} tidak tersedia untuk akun ini. Ubah OPENAI_MODEL.`],
    429: ["openai_quota", "Batas pemakaian atau saldo OpenAI habis."],
  };
  const [code, message] = map[status] || ["openai_error", `OpenAI error ${status}.`];
  return err(status === 429 ? 429 : 502, code, message);
}

async function handleTts(body, env) {
  if (!env.ELEVENLABS_API_KEY) return err(503, "no_elevenlabs_key", "ELEVENLABS_API_KEY belum diatur di backend.");
  const text = stripForSpeech(body.text || "").slice(0, MAX_TTS_CHARS);
  if (!text) return err(400, "bad_text", "Teks kosong.");
  const custom = /^[A-Za-z0-9]{10,40}$/.test(String(body.voice_id || "")) ? String(body.voice_id) : "";
  const voice = custom || env.ELEVENLABS_VOICE_ID || DEFAULTS.ELEVENLABS_VOICE_ID;
  const model = env.ELEVENLABS_MODEL || DEFAULTS.ELEVENLABS_MODEL;

  let r;
  try {
    r = await fetchWithTimeout(
      `https://api.elevenlabs.io/v1/text-to-speech/${encodeURIComponent(voice)}?output_format=mp3_44100_64`,
      {
        method: "POST",
        headers: { "xi-api-key": env.ELEVENLABS_API_KEY, "Content-Type": "application/json", Accept: "audio/mpeg" },
        body: JSON.stringify({
          text,
          model_id: model,
          language_code: "id",
          voice_settings: { stability: 0.45, similarity_boost: 0.8, style: 0.2, use_speaker_boost: true, speed: 1.0 },
        }),
      },
      25000,
    );
  } catch (e) {
    return err(504, "tts_timeout", "Layanan suara tidak merespons tepat waktu.");
  }
  if (!r.ok) {
    const map = {
      401: ["tts_auth", "API key ElevenLabs tidak valid."],
      404: ["tts_voice", "Voice ID tidak ditemukan. Tambahkan suaranya ke 'My Voices' di ElevenLabs atau ubah ELEVENLABS_VOICE_ID."],
      422: ["tts_params", "Parameter suara ditolak ElevenLabs."],
      429: ["tts_quota", "Kuota karakter ElevenLabs habis atau terlalu banyak permintaan."],
    };
    const [code, message] = map[r.status] || ["tts_error", `ElevenLabs error ${r.status}.`];
    return err(r.status === 429 ? 429 : 502, code, message);
  }
  return new Response(r.body, {
    status: 200,
    headers: { "Content-Type": "audio/mpeg", "Cache-Control": "private, max-age=86400", ...CORS },
  });
}

async function handleClone(request, env) {
  if (!env.ELEVENLABS_API_KEY) return err(503, "no_elevenlabs_key", "ELEVENLABS_API_KEY belum diatur di backend.");
  let form;
  try { form = await request.formData(); } catch { return err(400, "bad_form", "Data rekaman tidak valid."); }
  if (form.get("consent") !== "yes") {
    return err(400, "no_consent", "Kloning hanya untuk suara Anda sendiri atau suara yang pemiliknya sudah memberi izin.");
  }
  const file = form.get("files");
  if (!file || typeof file === "string" || file.size < 20000) return err(400, "short", "Rekaman terlalu pendek. Rekam 1–2 menit.");
  if (file.size > 20 * 1024 * 1024) return err(400, "big", "Rekaman terlalu besar.");
  const name = String(form.get("name") || "Suara NOVA").slice(0, 40) || "Suara NOVA";
  const out = new FormData();
  out.append("name", name);
  out.append("description", "Dibuat dari aplikasi NOVA dengan persetujuan pemilik suara.");
  out.append("remove_background_noise", "true");
  out.append("files", file, "sample.m4a");
  let r;
  try {
    r = await fetchWithTimeout("https://api.elevenlabs.io/v1/voices/add", {
      method: "POST", headers: { "xi-api-key": env.ELEVENLABS_API_KEY }, body: out,
    }, 80000);
  } catch {
    return err(504, "clone_timeout", "ElevenLabs tidak merespons tepat waktu.");
  }
  const data = await r.json().catch(() => ({}));
  if (!r.ok || !data.voice_id) {
    const map = { 401: "API key ElevenLabs tidak valid.", 402: "Paket ElevenLabs Anda belum mendukung kloning suara.", 403: "Paket ElevenLabs Anda belum mendukung kloning suara.", 429: "Kuota ElevenLabs habis." };
    return err(502, "clone_failed", map[r.status] || `Kloning gagal (ElevenLabs ${r.status}).`);
  }
  return json({ voice_id: data.voice_id, name });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS });

    if (url.pathname === "/" || url.pathname === "/health") {
      return json({
        ok: true,
        service: "NOVA backend",
        openai: !!env.OPENAI_API_KEY,
        elevenlabs: !!env.ELEVENLABS_API_KEY,
        protected: !!env.APP_KEY,
        model: env.OPENAI_MODEL || DEFAULTS.OPENAI_MODEL,
      });
    }

    if (request.method !== "POST") return err(405, "method", "Gunakan POST.");
    if (env.APP_KEY && request.headers.get("X-Nova-Key") !== env.APP_KEY) {
      return err(401, "app_key", "Kunci aplikasi salah. Periksa Pengaturan NOVA.");
    }
    const ip = request.headers.get("CF-Connecting-IP") || "local";
    if (rateLimited(ip)) return err(429, "rate", "Terlalu banyak permintaan. Coba lagi sebentar.");

    if (url.pathname === "/voice/clone") return handleClone(request, env);

    let body;
    try {
      body = await request.json();
    } catch {
      return err(400, "bad_json", "Body harus JSON.");
    }

    if (url.pathname === "/chat") return handleChat(body, env);
    if (url.pathname === "/tts") return handleTts(body, env);
    return err(404, "not_found", "Endpoint tidak dikenal.");
  },
};

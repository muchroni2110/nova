package id.nova.asisten;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.database.Cursor;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.speech.tts.Voice;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.AlarmClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private WebView web;
    private SpeechRecognizer recognizer;
    private TextToSpeech tts;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newFixedThreadPool(3);
    private MediaPlayer player;
    private float volume = 1f;
    private volatile int voiceSeq = 0;
    private final LocalLlm llm = new LocalLlm();
    private NeuralTts neural;
    private final NeuralTts.Listener neuralListener = (ev, data) -> js(ev, data);
    private long downloadId = -1;
    private String downloadName = null;
    private ValueCallback<Uri[]> fileCb;
    private static final int PICK_FILES = 42;
    private MediaRecorder recorder;
    private File recFile;
    private long recStartMs;
    private volatile String lastUtterance = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(0xFF04121C);
        getWindow().setNavigationBarColor(0xFF04121C);

        neural = new NeuralTts(this);
        web = new WebView(this);
        web.setBackgroundColor(0xFF04121C);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);

        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (url.startsWith("file:")) return false;
                openUrl(url);
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);
                try {
                    startActivityForResult(i, PICK_FILES);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });
        web.loadUrl("file:///android_asset/index.html");

        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                tts.setLanguage(new Locale("id", "ID"));
                tts.setPitch(0.92f);
                tts.setSpeechRate(1.0f);
                pickBestVoice();
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) { js("speakStart", "device"); }
                    @Override public void onDone(String id) { if (id.equals(lastUtterance)) js("speakEnd", ""); }
                    @Override public void onError(String id) { js("speakEnd", ""); }
                });
            }
        });

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
        }
    }

    private void js(String event, String data) {
        final String q = JSONObject.quote(data == null ? "" : data);
        main.post(() -> web.evaluateJavascript(
                "window.onNative&&window.onNative('" + event + "'," + q + ")", null));
    }

    // ---------- Membuka aplikasi & tautan ----------
    private boolean openPackage(String pkg) {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) return false;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean openUrl(String url) {
        try {
            Intent i;
            if (url.startsWith("intent:")) {
                i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                i.setComponent(null);
                i.setSelector(null);
                String pkg = i.getPackage();
                if (pkg != null && getPackageManager().getLaunchIntentForPackage(pkg) == null) {
                    String fb = i.getStringExtra("browser_fallback_url");
                    if (fb != null) return openUrl(fb);
                    return openUrl("market://details?id=" + pkg);
                }
            } else {
                i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean start(Intent i) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean torch(boolean on) {
        try {
            CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
            for (String id : cm.getCameraIdList()) {
                Boolean flash = cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (flash != null && flash) {
                    cm.setTorchMode(id, on);
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    // ---------- Suara HP terbaik untuk Bahasa Indonesia ----------
    private void pickBestVoice() {
        try {
            Voice best = null;
            int bestScore = -1;
            boolean net = online();
            for (Voice v : tts.getVoices()) {
                String lang = v.getLocale().getLanguage();
                if (!lang.equals("id") && !lang.equals("in")) continue;
                if (v.getFeatures() != null && v.getFeatures().contains("notInstalled")) continue;
                if (v.isNetworkConnectionRequired() && !net) continue;
                int score = v.getQuality() * 10 + (v.getName().toLowerCase().contains("male") ? 1 : 0);
                if (score > bestScore) { best = v; bestScore = score; }
            }
            if (best != null) tts.setVoice(best);
        } catch (Exception ignored) {}
    }

    /** Ucapkan per kalimat dengan nada/kecepatan berbeda dan jeda alami. JSON: [{t,p,r,s}] */
    private void speakNatural(String json) {
        if (tts == null) return;
        try {
            JSONArray arr = new JSONArray(json);
            tts.stop();
            for (int k = 0; k < arr.length(); k++) {
                JSONObject seg = arr.getJSONObject(k);
                String id = "nova-" + System.nanoTime() + "-" + k;
                tts.setPitch((float) seg.optDouble("p", 0.92));
                tts.setSpeechRate((float) seg.optDouble("r", 1.0));
                Bundle b = new Bundle();
                b.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume);
                if (k == arr.length() - 1) lastUtterance = id;
                tts.speak(seg.optString("t"), k == 0 ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, b, id);
                int pause = seg.optInt("s", 0);
                if (pause > 0 && k < arr.length() - 1) tts.playSilentUtterance(pause, TextToSpeech.QUEUE_ADD, id + "-s");
            }
        } catch (Exception e) {
            js("speakEnd", "");
        }
    }

    // ---------- Rekam suara (untuk kloning suara sendiri, dengan persetujuan) ----------
    private boolean recStart() {
        try {
            recStop();
            recFile = new File(getCacheDir(), "sample.m4a");
            recorder = android.os.Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioEncodingBitRate(192000);
            recorder.setAudioSamplingRate(44100);
            recorder.setOutputFile(recFile.getAbsolutePath());
            recorder.prepare();
            recorder.start();
            recStartMs = System.currentTimeMillis();
            return true;
        } catch (Exception e) {
            recorder = null;
            return false;
        }
    }

    private long recStop() {
        if (recorder == null) return 0;
        long ms = System.currentTimeMillis() - recStartMs;
        try { recorder.stop(); } catch (Exception e) { ms = 0; }
        try { recorder.release(); } catch (Exception ignored) {}
        recorder = null;
        return ms;
    }

    private void uploadClone(String base, String key, String name) {
        net.execute(() -> {
            JSONObject o = new JSONObject();
            HttpURLConnection c = null;
            try {
                if (recFile == null || !recFile.exists()) throw new Exception("rekaman tidak ditemukan");
                String boundary = "nova" + System.nanoTime();
                c = (HttpURLConnection) new URL(base + "/voice/clone").openConnection();
                c.setRequestMethod("POST");
                c.setConnectTimeout(15000);
                c.setReadTimeout(90000);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
                if (key != null && !key.isEmpty()) c.setRequestProperty("X-Nova-Key", key);
                try (OutputStream os = c.getOutputStream()) {
                    String head = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"name\"\r\n\r\n" + name + "\r\n"
                            + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"consent\"\r\n\r\nyes\r\n"
                            + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"files\"; filename=\"sample.m4a\"\r\nContent-Type: audio/mp4\r\n\r\n";
                    os.write(head.getBytes(StandardCharsets.UTF_8));
                    try (java.io.FileInputStream in = new java.io.FileInputStream(recFile)) {
                        byte[] buf = new byte[16384]; int n;
                        while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    }
                    os.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
                }
                int st = c.getResponseCode();
                InputStream is = st >= 400 ? c.getErrorStream() : c.getInputStream();
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                if (is != null) { byte[] buf = new byte[4096]; int n; while ((n = is.read(buf)) > 0) bo.write(buf, 0, n); is.close(); }
                o.put("status", st);
                o.put("body", new String(bo.toByteArray(), StandardCharsets.UTF_8));
            } catch (Exception e) {
                try { o.put("status", 0); o.put("error", String.valueOf(e.getMessage())); } catch (Exception ignored) {}
            } finally {
                if (c != null) c.disconnect();
                if (recFile != null) recFile.delete();      // rekaman tidak disimpan di HP
            }
            js("clone", o.toString());
        });
    }

    // ---------- Jaringan ----------
    private boolean online() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            NetworkCapabilities c = cm.getNetworkCapabilities(cm.getActiveNetwork());
            return c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return true;
        }
    }

    private static class HttpResult { int status; byte[] body; String error; }

    private HttpResult http(String method, String url, String body, String key, int timeoutMs) {
        HttpResult res = new HttpResult();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(10000);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("Content-Type", "application/json");
            if (key != null && !key.isEmpty()) c.setRequestProperty("X-Nova-Key", key);
            if (body != null) {
                c.setDoOutput(true);
                try (OutputStream os = c.getOutputStream()) { os.write(body.getBytes(StandardCharsets.UTF_8)); }
            }
            res.status = c.getResponseCode();
            InputStream is = res.status >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (is != null) {
                byte[] buf = new byte[8192]; int n;
                while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
                is.close();
            }
            res.body = bo.toByteArray();
        } catch (java.net.SocketTimeoutException e) {
            res.status = 0; res.error = "timeout";
        } catch (Exception e) {
            res.status = 0; res.error = online() ? "network" : "offline";
        } finally {
            if (c != null) c.disconnect();
        }
        return res;
    }

    private static String sha(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 16; i++) b.append(String.format("%02x", d[i]));
            return b.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }

    // ---------- Suara premium (ElevenLabs via backend) + cache ----------
    private String voiceOverride = "";

    private File cacheFile(String base, String text) {
        File dir = new File(getCacheDir(), "voice");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, sha(base + "|" + voiceOverride + "|" + text) + ".mp3");
    }

    private void trimCache() {
        File dir = new File(getCacheDir(), "voice");
        File[] files = dir.listFiles();
        if (files == null) return;
        long total = 0;
        for (File f : files) total += f.length();
        if (total < 30L * 1024 * 1024) return;               // batas cache 30 MB
        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : files) {
            if (total < 20L * 1024 * 1024) break;
            total -= f.length();
            f.delete();
        }
    }

    private void voice(String base, String key, String text) {
        final int seq = ++voiceSeq;
        main.post(this::stopAudio);
        net.execute(() -> {
            File f = cacheFile(base, text);
            boolean cached = f.exists() && f.length() > 0;
            if (!cached) {
                JSONObject o = new JSONObject();
                try { o.put("text", text); if (!voiceOverride.isEmpty()) o.put("voice_id", voiceOverride); } catch (Exception ignored) {}
                HttpResult r = http("POST", base + "/tts", o.toString(), key, 30000);
                if (seq != voiceSeq) return;                      // sudah diinterupsi
                if (r.status != 200 || r.body == null || r.body.length < 100) {
                    String msg = r.error != null ? r.error : ("http " + r.status);
                    try {
                        if (r.body != null) msg = new JSONObject(new String(r.body, StandardCharsets.UTF_8))
                                .getJSONObject("error").getString("message");
                    } catch (Exception ignored) {}
                    js("voiceFail", msg);
                    return;
                }
                try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(r.body); }
                catch (Exception e) { js("voiceFail", "cache"); return; }
                trimCache();
            } else {
                f.setLastModified(System.currentTimeMillis());
            }
            if (seq != voiceSeq) return;
            main.post(() -> play(f, seq, cached));
        });
    }

    private void play(File f, int seq, boolean cached) {
        if (seq != voiceSeq) return;
        try {
            stopAudio();
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            player.setDataSource(f.getAbsolutePath());
            player.setVolume(volume, volume);
            player.setOnCompletionListener(mp -> { stopAudio(); js("speakEnd", ""); });
            player.setOnErrorListener((mp, w, x) -> { stopAudio(); f.delete(); js("voiceFail", "play"); return true; });
            player.prepare();
            player.start();
            js("speakStart", cached ? "cache" : "net");
        } catch (Exception e) {
            f.delete();
            js("voiceFail", "play");
        }
    }

    private void stopAudio() {
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
    }

    // ---------- AI offline: model GGUF di penyimpanan aplikasi ----------
    private File modelDir() {
        File d = getExternalFilesDir("models");
        if (d == null) d = new File(getFilesDir(), "models");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static boolean safeName(String n) {
        return n != null && n.matches("[A-Za-z0-9._-]+\\.(gguf|tar\\.bz2)");
    }

    private void startModelDownload(String url, String name) {
        try {
            if (!safeName(name) || !url.startsWith("https://")) { js("dl", "{\"state\":\"error\",\"error\":\"bad\"}"); return; }
            File part = new File(modelDir(), name + ".part");
            if (part.exists()) part.delete();
            DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            r.setTitle("NOVA — model AI offline");
            r.setDescription(name);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE);
            r.setDestinationUri(Uri.fromFile(part));
            r.setAllowedOverMetered(true);
            r.setAllowedOverRoaming(false);
            downloadId = dm.enqueue(r);
            downloadName = name;
            main.postDelayed(this::pollDownload, 800);
        } catch (Exception e) {
            js("dl", "{\"state\":\"error\",\"error\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}");
        }
    }

    private void pollDownload() {
        if (downloadId < 0) return;
        DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
        try (Cursor c = dm.query(new DownloadManager.Query().setFilterById(downloadId))) {
            if (c == null || !c.moveToFirst()) { js("dl", "{\"state\":\"error\",\"error\":\"dibatalkan\"}"); downloadId = -1; return; }
            int status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
            long done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
            long total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
            JSONObject o = new JSONObject();
            o.put("name", downloadName);
            o.put("done", done);
            o.put("total", total);
            if (status == DownloadManager.STATUS_SUCCESSFUL) {
                File part = new File(modelDir(), downloadName + ".part");
                File fin = new File(modelDir(), downloadName);
                if (fin.exists()) fin.delete();
                boolean ok = part.renameTo(fin);
                if (ok && downloadName.endsWith(".tar.bz2")) {
                    o.put("state", "installing");                 // suara neural: ekstrak dulu
                    neural.install(fin, neuralListener);
                } else {
                    o.put("state", ok ? "done" : "error");
                    if (!ok) o.put("error", "gagal menyimpan file");
                }
                downloadId = -1;
            } else if (status == DownloadManager.STATUS_FAILED) {
                o.put("state", "error");
                o.put("error", "unduhan gagal (kode " + c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)) + ")");
                downloadId = -1;
            } else {
                o.put("state", status == DownloadManager.STATUS_PAUSED ? "paused" : "running");
                main.postDelayed(this::pollDownload, 1000);
            }
            js("dl", o.toString());
        } catch (Exception e) {
            main.postDelayed(this::pollDownload, 1500);
        }
    }

    // ---------- Pengenalan suara ----------
    private void startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            js("error", "9");
            js("end", "");
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            js("error", "nosr");
            js("end", "");
            return;
        }
        if (recognizer != null) recognizer.destroy();
        recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle b) { js("start", ""); }
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float v) {}
            @Override public void onBufferReceived(byte[] b) {}
            @Override public void onEndOfSpeech() {}
            @Override public void onEvent(int t, Bundle b) {}
            @Override public void onError(int code) {
                js("error", String.valueOf(code));
                js("end", "");
            }
            @Override public void onPartialResults(Bundle b) {
                ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (r != null && !r.isEmpty()) js("partial", r.get(0));
            }
            @Override public void onResults(Bundle b) {
                ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (r != null && !r.isEmpty()) js("result", r.get(0));
                js("end", "");
            }
        });
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        if (!online()) i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        recognizer.startListening(i);
    }

    // ---------- Jembatan ke halaman ----------
    public class Bridge {
        @JavascriptInterface public void listen() { main.post(MainActivity.this::startListening); }

        @JavascriptInterface public void stopListen() {
            main.post(() -> { if (recognizer != null) recognizer.stopListening(); });
        }

        @JavascriptInterface public void speak(String text) {
            if (tts != null) {
                lastUtterance = "nova";
                Bundle p = new Bundle();
                p.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume);
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, p, "nova");
            }
        }

        @JavascriptInterface public void stopSpeak() {
            voiceSeq++;
            neural.stop();
            if (tts != null) tts.stop();
            main.post(MainActivity.this::stopAudio);
        }

        // ----- Suara neural offline (Piper Indonesia via sherpa-onnx) -----
        @JavascriptInterface public String neuralStatus() {
            JSONObject o = new JSONObject();
            try {
                boolean ok = neural.installed();
                o.put("installed", ok);
                o.put("size", ok ? neural.sizeBytes() : 0L);
                o.put("voice", NeuralTts.VOICE);
            } catch (Exception ignored) {}
            return o.toString();
        }

        @JavascriptInterface public void neuralSpeak(String json) {
            if (tts != null) tts.stop();
            main.post(MainActivity.this::stopAudio);
            neural.setVolume(volume);
            neural.speak(json, neuralListener);
        }

        @JavascriptInterface public boolean neuralDelete() { return neural.delete(); }

        @JavascriptInterface public void neuralPitch(float f) { neural.setPitch(f); }

        @JavascriptInterface public void speakNatural(String json) { main.post(() -> MainActivity.this.speakNatural(json)); }

        @JavascriptInterface public void setVoiceId(String id) {
            voiceOverride = (id != null && id.matches("[A-Za-z0-9]{10,40}")) ? id : "";
        }

        @JavascriptInterface public boolean recStart() {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false;
            return MainActivity.this.recStart();
        }

        @JavascriptInterface public long recStop() { return MainActivity.this.recStop(); }

        @JavascriptInterface public void cloneVoice(String base, String key, String name) {
            uploadClone(base, key, name.replaceAll("[^A-Za-z0-9 _-]", "").trim());
        }

        /** Suara premium lewat backend; jika gagal → event voiceFail (halaman memakai TTS HP). */
        @JavascriptInterface public void voice(String base, String key, String text) {
            MainActivity.this.voice(base, key, text);
        }

        @JavascriptInterface public void setVolume(float v) {
            volume = Math.max(0f, Math.min(1f, v));
            neural.setVolume(volume);
            main.post(() -> { if (player != null) player.setVolume(volume, volume); });
        }

        @JavascriptInterface public boolean online() { return MainActivity.this.online(); }

        /** POST JSON asinkron; hasil dikirim lewat event "http" {id,status,body,error}. */
        @JavascriptInterface public void post(String id, String url, String body, String key, int timeoutMs) {
            net.execute(() -> {
                HttpResult r = http(body == null ? "GET" : "POST", url, body, key, timeoutMs > 0 ? timeoutMs : 35000);
                JSONObject o = new JSONObject();
                try {
                    o.put("id", id);
                    o.put("status", r.status);
                    o.put("body", r.body == null ? "" : new String(r.body, StandardCharsets.UTF_8));
                    if (r.error != null) o.put("error", r.error);
                } catch (Exception ignored) {}
                js("http", o.toString());
            });
        }

        @JavascriptInterface public void get(String id, String url, String key) { post(id, url, null, key, 15000); }

        // ----- AI offline -----
        /** JSON: {"files":[{"name","size"}],"loaded":name|null,"downloading":name|null} */
        @JavascriptInterface public String localModels() {
            JSONObject o = new JSONObject();
            try {
                JSONArray arr = new JSONArray();
                File[] fs = modelDir().listFiles();
                if (fs != null) for (File f : fs) {
                    if (!f.getName().endsWith(".gguf")) continue;
                    JSONObject m = new JSONObject();
                    m.put("name", f.getName());
                    m.put("size", f.length());
                    arr.put(m);
                }
                o.put("files", arr);
                String lp = llm.getLoadedPath();
                o.put("loaded", lp == null ? JSONObject.NULL : new File(lp).getName());
                o.put("downloading", downloadId >= 0 ? downloadName : JSONObject.NULL);
            } catch (Exception ignored) {}
            return o.toString();
        }

        @JavascriptInterface public void downloadModel(String url, String name) {
            main.post(() -> startModelDownload(url, name));
        }

        @JavascriptInterface public void cancelDownload() {
            main.post(() -> {
                if (downloadId >= 0) {
                    ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).remove(downloadId);
                    downloadId = -1;
                    js("dl", "{\"state\":\"cancelled\"}");
                }
            });
        }

        @JavascriptInterface public boolean deleteModel(String name) {
            if (!safeName(name)) return false;
            File f = new File(modelDir(), name);
            String lp = llm.getLoadedPath();
            if (lp != null && lp.equals(f.getAbsolutePath())) llm.release();
            return f.delete();
        }

        /** Jawaban AI offline; hasil lewat event "llm" {id, ok, text, tps}. */
        @JavascriptInterface public void localAsk(String id, String name, String prompt, String system, int maxTokens) {
            File f = new File(modelDir(), safeName(name) ? name : "_");
            if (!f.exists()) {
                js("llm", "{\"id\":" + JSONObject.quote(id) + ",\"ok\":false,\"text\":\"model belum diunduh\"}");
                return;
            }
            int threads = Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors() - 2));
            llm.complete(f.getAbsolutePath(), prompt, system, Math.max(32, Math.min(512, maxTokens)), threads,
                    (ok, text, tps) -> {
                        JSONObject o = new JSONObject();
                        try {
                            o.put("id", id);
                            o.put("ok", ok);
                            o.put("text", text);
                            o.put("tps", (double) tps);
                        } catch (Exception ignored) {}
                        js("llm", o.toString());
                    });
        }

        @JavascriptInterface public boolean modelLoaded(String name) {
            String lp = llm.getLoadedPath();
            return lp != null && new File(lp).getName().equals(name);
        }

        // ----- Basis pengetahuan -----
        @JavascriptInterface public boolean kbSave(String name, String json) {
            if (!kbName(name)) return false;
            try (FileOutputStream fo = new FileOutputStream(new File(kbDir(), name))) {
                fo.write(json.getBytes(StandardCharsets.UTF_8));
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface public String kbList() {
            JSONArray arr = new JSONArray();
            File[] fs = kbDir().listFiles();
            if (fs != null) for (File f : fs) if (f.getName().endsWith(".json")) arr.put(f.getName());
            return arr.toString();
        }

        @JavascriptInterface public String kbRead(String name) {
            if (!kbName(name)) return "";
            File f = new File(kbDir(), name);
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384]; int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                return new String(bo.toByteArray(), StandardCharsets.UTF_8);
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface public boolean kbDelete(String name) {
            return kbName(name) && new File(kbDir(), name).delete();
        }

        @JavascriptInterface public void clearVoiceCache() {
            File[] fs = new File(getCacheDir(), "voice").listFiles();
            if (fs != null) for (File f : fs) f.delete();
        }

        @JavascriptInterface public boolean openPackage(String pkg) { return MainActivity.this.openPackage(pkg); }

        @JavascriptInterface public boolean openUrl(String url) { return MainActivity.this.openUrl(url); }

        @JavascriptInterface public String apps() {
            JSONArray arr = new JSONArray();
            try {
                Intent q = new Intent(Intent.ACTION_MAIN);
                q.addCategory(Intent.CATEGORY_LAUNCHER);
                PackageManager pm = getPackageManager();
                List<ResolveInfo> list = pm.queryIntentActivities(q, 0);
                for (ResolveInfo ri : list) {
                    JSONObject o = new JSONObject();
                    o.put("n", ri.loadLabel(pm).toString());
                    o.put("p", ri.activityInfo.packageName);
                    arr.put(o);
                }
            } catch (Exception ignored) {}
            return arr.toString();
        }

        @JavascriptInterface public boolean system(String what, int a, int b) {
            switch (what) {
                case "kamera": return start(new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA));
                case "video": return start(new Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA));
                case "pengaturan": return start(new Intent(Settings.ACTION_SETTINGS));
                case "wifi": return start(new Intent(Settings.ACTION_WIFI_SETTINGS));
                case "bluetooth": return start(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
                case "lokasi": return start(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
                case "senter_on": return torch(true);
                case "senter_off": return torch(false);
                case "alarm_list": return start(new Intent(AlarmClock.ACTION_SHOW_ALARMS));
                case "alarm": {
                    Intent i = new Intent(AlarmClock.ACTION_SET_ALARM);
                    i.putExtra(AlarmClock.EXTRA_HOUR, a);
                    i.putExtra(AlarmClock.EXTRA_MINUTES, b);
                    i.putExtra(AlarmClock.EXTRA_MESSAGE, "NOVA");
                    i.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
                    return start(i);
                }
                case "timer": {
                    Intent i = new Intent(AlarmClock.ACTION_SET_TIMER);
                    i.putExtra(AlarmClock.EXTRA_LENGTH, a);
                    i.putExtra(AlarmClock.EXTRA_MESSAGE, "NOVA");
                    i.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
                    return start(i);
                }
                default: return false;
            }
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK_FILES || fileCb == null) return;
        Uri[] out = null;
        if (res == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                int n = data.getClipData().getItemCount();
                out = new Uri[n];
                for (int k = 0; k < n; k++) out[k] = data.getClipData().getItemAt(k).getUri();
            } else if (data.getData() != null) {
                out = new Uri[]{data.getData()};
            }
        }
        fileCb.onReceiveValue(out);
        fileCb = null;
    }

    // ---------- Basis pengetahuan: disimpan sebagai JSON di penyimpanan internal ----------
    private File kbDir() {
        File d = new File(getFilesDir(), "kb");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static boolean kbName(String n) {
        return n != null && n.matches("[A-Za-z0-9_-]{1,64}\\.json");
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= 15) { llm.release(); neural.release(); }   // TRIM_MEMORY_RUNNING_CRITICAL atau lebih buruk
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (recognizer != null) recognizer.destroy();
        if (tts != null) tts.shutdown();
        stopAudio();
        recStop();
        net.shutdownNow();
        llm.shutdown();
        neural.shutdown();
        super.onDestroy();
    }
}

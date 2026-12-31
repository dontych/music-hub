package com.olivia.musichub;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Music Hub v0.4. Главный сервис — VK Музыка.
 *
 * У VK нет официального API воспроизведения для сторонних приложений,
 * поэтому музыка играет в официальном приложении VK Музыка, а Music Hub:
 *  - открывает VK Музыку и поиск в ней;
 *  - видит текущий трек и управляет воспроизведением через системный
 *    MediaController (нужен доступ к уведомлениям, включается в Настройках);
 *  - хранит свои плейлисты, показывает Bluetooth-устройства;
 *  - сам обновляется с GitHub (version.json + APK).
 */
public class MainActivity extends Activity {

    static final int BG = Color.parseColor("#0B0B10");
    static final int CARD = Color.argb(96, 34, 30, 22);
    static final int CARD2 = Color.argb(120, 44, 39, 28);
    static final int LINE = Color.parseColor("#2B2B38");
    static final int TEXT = Color.parseColor("#F7F3EA");
    static final int MUTED = Color.argb(205, 233, 227, 211);
    static final int ACCENT = Color.parseColor("#8A8464");
    static final int ACCENT2 = Color.parseColor("#4A4432");
    static final int LILAC = Color.parseColor("#EDE5D3");
    static final int VK_BLUE = Color.parseColor("#0077FF");

    static final String DEFAULT_UPDATE_URL =
            "https://raw.githubusercontent.com/dontych/music-hub/main/version.json";
    static final int REQ_BT = 43;

    static class Service {
        final String id, name, note, url;
        final int color;
        Service(String id, String name, String note, String url, String color) {
            this.id = id; this.name = name; this.note = note; this.url = url;
            this.color = Color.parseColor(color);
        }
    }

    static final Service[] SERVICES = {
        new Service("vk", "VK Музыка", "Главный сервис · официальное приложение",
                "https://vk.com/music", "#0077FF"),
        new Service("yandex", "Яндекс Музыка", "Откроет официальное приложение",
                "https://music.yandex.ru", "#FC3F1D"),
        new Service("youtube", "YouTube Music", "Откроет официальное приложение",
                "https://music.youtube.com", "#FF0000"),
        new Service("apple", "Apple Music", "Нужен аккаунт разработчика Apple",
                "https://music.apple.com", "#FA2C55"),
        new Service("tidal", "TIDAL", "Нужна регистрация в TIDAL Developer",
                "https://tidal.com", "#333340"),
        new Service("soundcloud", "SoundCloud", "Нужен ключ API (Artist Pro)",
                "https://soundcloud.com", "#FF5500"),
        new Service("deezer", "Deezer", "Доступ к API по заявке",
                "https://www.deezer.com", "#A238FF"),
        new Service("amazon", "Amazon Music", "API в закрытой бете",
                "https://music.amazon.com", "#00A8E1"),
    };

    static class Track {
        String title, artist;
        Track(String t, String a) { title = t; artist = a; }
    }

    static class Playlist {
        String name;
        List<Track> tracks = new ArrayList<>();
        Playlist(String n) { name = n; }
    }

    final List<Playlist> playlists = new ArrayList<>();
    int tab = 0;
    int openPlaylist = -1;
    String searchQuery = "";

    final Handler handler = new Handler(Looper.getMainLooper());
    SharedPreferences prefs;

    LinearLayout content;
    TextView playerTitle, playerSub, timeLabel;
    Button playButton;
    SeekBar seekBar;
    Button[] tabButtons = new Button[4];
    boolean seekFromUser = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("musichub", MODE_PRIVATE);
        if (!prefs.contains("updateManifestUrl")) {
            prefs.edit().putString("updateManifestUrl", DEFAULT_UPDATE_URL).apply();
        }
        loadPlaylists();
        buildUi();
        showTab(0);
        MediaListenerService.onChanged = () -> handler.post(this::updatePlayerBar);
        handler.post(playerTick);
        if (prefs.getBoolean("autoUpdate", true)) {
            handler.postDelayed(() -> checkForUpdates(false), 2500);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updatePlayerBar();
        if (tab == 3) renderContent();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(playerTick);
        super.onDestroy();
    }

    final Runnable playerTick = new Runnable() {
        @Override public void run() {
            updatePlayerBar();
            handler.postDelayed(this, 1000);
        }
    };

    // ---------- свои плейлисты ----------
    void loadPlaylists() {
        try {
            JSONArray arr = new JSONArray(prefs.getString("playlists3", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Playlist p = new Playlist(o.getString("name"));
                JSONArray ts = o.optJSONArray("tracks");
                if (ts != null) {
                    for (int j = 0; j < ts.length(); j++) {
                        JSONObject t = ts.getJSONObject(j);
                        p.tracks.add(new Track(t.getString("title"),
                                t.optString("artist", "")));
                    }
                }
                playlists.add(p);
            }
        } catch (Exception ignored) {}
    }

    void savePlaylists() {
        try {
            JSONArray arr = new JSONArray();
            for (Playlist p : playlists) {
                JSONObject o = new JSONObject();
                o.put("name", p.name);
                JSONArray ts = new JSONArray();
                for (Track t : p.tracks) {
                    JSONObject to = new JSONObject();
                    to.put("title", t.title);
                    to.put("artist", t.artist);
                    ts.put(to);
                }
                o.put("tracks", ts);
                arr.put(o);
            }
            prefs.edit().putString("playlists3", arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    // ============================================================
    //  Интерфейс
    // ============================================================
    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        if (Color.alpha(color) < 255) {
            // кромка стекла, как в iOS
            d.setStroke(Math.max(1, dp(1)), Color.argb(90, 255, 255, 255));
        }
        return d;
    }

    /** Тёплый пейзажный фон: бежевое небо, горы, туман, тёмный низ. */
    static class AuroraDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        @Override public void draw(Canvas canvas) {
            int w = getBounds().width();
            int h = getBounds().height();
            paint.setShader(new android.graphics.LinearGradient(0, 0, 0, h,
                    new int[]{Color.parseColor("#DDD6C6"),
                              Color.parseColor("#A79E83"),
                              Color.parseColor("#5C5540"),
                              Color.parseColor("#211D15")},
                    new float[]{0f, 0.38f, 0.68f, 1f},
                    Shader.TileMode.CLAMP));
            canvas.drawRect(getBounds(), paint);
            paint.setShader(null);

            // бледное солнце
            paint.setColor(Color.argb(90, 247, 243, 234));
            canvas.drawCircle(w * 0.78f, h * 0.16f, w * 0.16f, paint);

            // дальние горы
            mountain(canvas, w, h, 0.42f, Color.argb(90, 90, 84, 64),
                    new float[]{0f, 0.30f, 0.52f, 0.78f, 1f},
                    new float[]{0.52f, 0.34f, 0.48f, 0.30f, 0.50f});
            // туман
            paint.setColor(Color.argb(70, 247, 243, 234));
            canvas.drawRect(0, h * 0.50f, w, h * 0.58f, paint);
            // ближние горы
            mountain(canvas, w, h, 0.62f, Color.argb(150, 52, 47, 35),
                    new float[]{0f, 0.24f, 0.46f, 0.72f, 1f},
                    new float[]{0.66f, 0.50f, 0.64f, 0.48f, 0.66f});
            // тёмный низ для текста и кнопок
            paint.setShader(new android.graphics.LinearGradient(0, h * 0.55f, 0, h,
                    Color.argb(0, 20, 17, 12), Color.argb(215, 20, 17, 12),
                    Shader.TileMode.CLAMP));
            canvas.drawRect(0, h * 0.55f, w, h, paint);
            paint.setShader(null);
        }

        private void mountain(Canvas canvas, int w, int h, float base,
                              int color, float[] xs, float[] ys) {
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(0, h);
            for (int i = 0; i < xs.length; i++) {
                path.lineTo(w * xs[i], h * ys[i]);
            }
            path.lineTo(w, h);
            path.close();
            paint.setColor(color);
            canvas.drawPath(path, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {
            paint.setColorFilter(cf);
        }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    GradientDrawable gradient() {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Color.argb(235, 46, 41, 30),
                          Color.argb(235, 28, 25, 18)});
        d.setCornerRadius(dp(999));
        d.setStroke(Math.max(1, dp(1)), Color.argb(120, 247, 243, 234));
        return d;
    }

    TextView text(String s, int sizeSp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    void buildUi() {
        LinearLayout root = column();
        root.setBackground(new AuroraDrawable());

        LinearLayout head = column();
        head.setPadding(dp(18), dp(18), dp(18), dp(6));
        TextView title = text("Music Hub", 32, TEXT, false);
        head.addView(title);
        TextView subtitle = text("VK МУЗЫКА · BLUETOOTH", 11, MUTED, false);
        subtitle.setLetterSpacing(0.35f);
        head.addView(subtitle);
        root.addView(head);

        EditText search = new EditText(this);
        search.setHint("Поиск в VK Музыке");
        search.setHintTextColor(MUTED);
        search.setTextColor(TEXT);
        search.setSingleLine(true);
        search.setBackground(rounded(Color.argb(110, 34, 30, 22), 999));
        search.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams sp = matchWrap();
        sp.setMargins(dp(18), dp(10), dp(18), dp(4));
        search.setLayoutParams(sp);
        search.setImeActionLabel("Найти", 3);
        search.setOnEditorActionListener((v, actionId, event) -> {
            openVkSearch(searchQuery);
            return true;
        });
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                searchQuery = s.toString().trim();
            }
            public void afterTextChanged(Editable s) {}
        });
        root.addView(search);

        ScrollView scroll = new ScrollView(this);
        content = column();
        content.setPadding(dp(18), dp(8), dp(18), dp(16));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(buildPlayerBar());

        LinearLayout tabs = row();
        tabs.setBackground(rounded(Color.argb(165, 30, 27, 20), 999));
        tabs.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams tabsParams = matchWrap();
        tabsParams.setMargins(dp(14), dp(2), dp(14), dp(14));
        tabs.setLayoutParams(tabsParams);
        String[] names = {"Главная", "Плейлисты", "Устройства", "Настройки"};
        for (int i = 0; i < 4; i++) {
            final int index = i;
            Button b = new Button(this);
            b.setText(names[i]);
            b.setAllCaps(false);
            b.setTextSize(12);
            b.setOnClickListener(v -> showTab(index));
            tabButtons[i] = b;
            tabs.addView(b, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(tabs);
        setContentView(root);
    }

    View buildPlayerBar() {
        LinearLayout bar = column();
        bar.setBackground(rounded(Color.argb(150, 30, 27, 20), 32));
        bar.setPadding(dp(14), dp(12), dp(14), dp(10));
        LinearLayout.LayoutParams bp = matchWrap();
        bp.setMargins(dp(12), dp(4), dp(12), dp(8));
        bar.setLayoutParams(bp);

        playerTitle = text("", 15, TEXT, true);
        playerSub = text("", 12, MUTED, false);
        bar.addView(playerTitle);
        bar.addView(playerSub);

        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {}
            public void onStartTrackingTouch(SeekBar s) { seekFromUser = true; }
            public void onStopTrackingTouch(SeekBar s) {
                seekFromUser = false;
                MediaController c = MediaListenerService.controller;
                if (c != null && c.getMetadata() != null) {
                    long duration = c.getMetadata()
                            .getLong(MediaMetadata.METADATA_KEY_DURATION);
                    if (duration > 0) {
                        c.getTransportControls()
                                .seekTo(duration * s.getProgress() / 1000);
                    }
                }
            }
        });
        bar.addView(seekBar);

        timeLabel = text("0:00 / 0:00", 11, MUTED, false);
        bar.addView(timeLabel);

        LinearLayout controls = row();
        controls.setGravity(Gravity.CENTER);
        controls.addView(controlButton("‹‹", v -> transport("previous")));
        playButton = controlButton("▶", v -> transport("toggle"));
        playButton.setBackground(gradient());
        playButton.setTextColor(Color.WHITE);
        controls.addView(playButton);
        controls.addView(controlButton("››", v -> transport("next")));
        bar.addView(controls);
        return bar;
    }

    Button controlButton(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(18);
        b.setTextColor(TEXT);
        b.setBackground(rounded(CARD2, 24));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(56), dp(48));
        p.setMargins(dp(6), dp(4), dp(6), dp(2));
        b.setLayoutParams(p);
        b.setOnClickListener(click);
        return b;
    }

    void showTab(int index) {
        tab = index;
        if (tab != 1) openPlaylist = -1;
        for (int i = 0; i < 4; i++) {
            tabButtons[i].setBackground(rounded(
                    i == tab ? Color.argb(70, 247, 243, 234)
                             : Color.argb(0, 255, 255, 255), 999));
            tabButtons[i].setTextColor(i == tab ? Color.WHITE : MUTED);
        }
        renderContent();
    }

    void renderContent() {
        if (content == null) return;
        content.removeAllViews();
        if (tab == 0) renderHome();
        else if (tab == 1) renderPlaylists();
        else if (tab == 2) renderDevices();
        else renderSettings();
    }

    TextView sectionTitle(String s) {
        TextView t = text(s.toUpperCase(Locale.ROOT), 11, MUTED, false);
        t.setLetterSpacing(0.35f);
        LinearLayout.LayoutParams p = matchWrap();
        p.setMargins(0, dp(18), 0, dp(8));
        t.setLayoutParams(p);
        return t;
    }

    Button bigGradientButton(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.WHITE);
        b.setBackground(gradient());
        b.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams p = matchWrap();
        p.setMargins(0, dp(12), 0, dp(4));
        b.setLayoutParams(p);
        b.setOnClickListener(click);
        return b;
    }

    Button plainButton(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(TEXT);
        b.setBackground(rounded(CARD2, 999));
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout.LayoutParams p = matchWrap();
        p.setMargins(0, dp(10), 0, dp(2));
        b.setLayoutParams(p);
        b.setOnClickListener(click);
        return b;
    }

    // ---------- Главная ----------
    void renderHome() {
        content.addView(bigGradientButton("+ Подключить сервис",
                v -> showConnectServiceDialog()));

        Button vk = new Button(this);
        vk.setText("▶ Открыть VK Музыку");
        vk.setAllCaps(false);
        vk.setTextSize(16);
        vk.setTypeface(Typeface.DEFAULT_BOLD);
        vk.setTextColor(Color.WHITE);
        vk.setBackground(rounded(Color.argb(235, 28, 25, 18), 999));
        vk.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams vp = matchWrap();
        vp.setMargins(0, dp(12), 0, dp(4));
        vk.setLayoutParams(vp);
        vk.setOnClickListener(v -> openVkMusic());
        content.addView(vk);

        if (!searchQuery.isEmpty()) {
            content.addView(plainButton("Найти в VK: «" + searchQuery + "»",
                    v -> openVkSearch(searchQuery)));
        }

        content.addView(sectionTitle("Сейчас играет"));
        Track now = currentTrack();
        if (now != null) {
            content.addView(text(now.title, 15, TEXT, true));
            content.addView(text(now.artist + " · VK Музыка", 12, MUTED, false));
            content.addView(text(
                    "Управление — кнопками плеера внизу, звук идёт на колонку "
                    + "или машину по Bluetooth.",
                    12, MUTED, false));
        } else if (!hasNotificationAccess()) {
            content.addView(text(
                    "Чтобы Music Hub видел трек из VK Музыки и управлял им, "
                    + "включите доступ к уведомлениям в Настройках. "
                    + "Это системный способ Android, пароль от VK не нужен.",
                    13, MUTED, false));
            content.addView(plainButton("Включить доступ к уведомлениям",
                    v -> openNotificationAccessSettings()));
        } else {
            content.addView(text(
                    "Пока ничего не играет. Откройте VK Музыку и включите трек — "
                    + "он появится здесь и в плеере внизу.",
                    13, MUTED, false));
        }
    }

    void showConnectServiceDialog() {
        LinearLayout list = column();
        list.setPadding(dp(8), dp(4), dp(8), dp(4));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Подключить сервис")
                .setMessage("Главный сервис — VK Музыка")
                .setView(scroll)
                .setPositiveButton("Закрыть", null)
                .create();

        for (Service s : SERVICES) {
            LinearLayout r = row();
            r.setPadding(dp(6), dp(10), dp(6), dp(10));

            TextView logo = text(s.name.substring(0, 1), 15, Color.WHITE, true);
            logo.setGravity(Gravity.CENTER);
            logo.setBackground(rounded(s.color, 12));
            r.addView(logo, new LinearLayout.LayoutParams(dp(40), dp(40)));

            LinearLayout texts = column();
            texts.setPadding(dp(12), 0, dp(8), 0);
            texts.addView(text(s.name, 14, TEXT, true));
            texts.addView(text(s.note, 12, MUTED, false));
            r.addView(texts, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button action = new Button(this);
            action.setAllCaps(false);
            action.setTextSize(12);
            action.setText("Открыть");
            action.setTextColor(Color.WHITE);
            action.setBackground(rounded(
                    s.id.equals("vk") ? VK_BLUE : CARD2, 999));
            action.setOnClickListener(v -> {
                dialog.dismiss();
                if (s.id.equals("vk")) openVkMusic();
                else openUrl(s.url);
            });
            r.addView(action);
            list.addView(r);
        }
        dialog.show();
    }

    void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Toast.makeText(this, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show();
        }
    }

    // ---------- VK Музыка ----------
    void openVkMusic() {
        String[] packages = {"com.vk.music", "com.vkontakte.android"};
        for (String pkg : packages) {
            Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                startActivity(launch);
                return;
            }
        }
        openUrl("https://vk.com/music");
    }

    void openVkSearch(String query) {
        if (query == null || query.trim().isEmpty()) return;
        openUrl("https://vk.com/search?c%5Bsection%5D=audio&c%5Bq%5D="
                + enc(query.trim()));
    }

    boolean hasNotificationAccess() {
        String enabled = Settings.Secure.getString(
                getContentResolver(), "enabled_notification_listeners");
        if (enabled == null) return false;
        ComponentName component = new ComponentName(this, MediaListenerService.class);
        return enabled.contains(component.flattenToString())
                || enabled.contains(getPackageName());
    }

    void openNotificationAccessSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (Exception e) {
            Toast.makeText(this, "Не удалось открыть настройки", Toast.LENGTH_SHORT).show();
        }
    }

    Track currentTrack() {
        MediaController c = MediaListenerService.controller;
        if (c == null || c.getMetadata() == null) return null;
        String title = c.getMetadata().getString(MediaMetadata.METADATA_KEY_TITLE);
        String artist = c.getMetadata().getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (title == null || title.isEmpty()) return null;
        return new Track(title, artist == null ? "" : artist);
    }

    boolean isPlaying() {
        MediaController c = MediaListenerService.controller;
        if (c == null || c.getPlaybackState() == null) return false;
        return c.getPlaybackState().getState() == PlaybackState.STATE_PLAYING;
    }

    void transport(String action) {
        MediaController c = MediaListenerService.controller;
        if (c == null) {
            if (!hasNotificationAccess()) {
                Toast.makeText(this,
                        "Включите доступ к уведомлениям в Настройках",
                        Toast.LENGTH_LONG).show();
                showTab(3);
            } else {
                Toast.makeText(this,
                        "Сначала включите трек в VK Музыке",
                        Toast.LENGTH_LONG).show();
            }
            return;
        }
        MediaController.TransportControls controls = c.getTransportControls();
        if (action.equals("toggle")) {
            if (isPlaying()) controls.pause(); else controls.play();
        } else if (action.equals("next")) {
            controls.skipToNext();
        } else if (action.equals("previous")) {
            controls.skipToPrevious();
        }
        handler.postDelayed(this::updatePlayerBar, 400);
    }

    void updatePlayerBar() {
        if (playerTitle == null) return;
        Track now = currentTrack();
        long duration = 0, position = 0;
        MediaController c = MediaListenerService.controller;
        if (c != null && c.getMetadata() != null) {
            duration = c.getMetadata().getLong(MediaMetadata.METADATA_KEY_DURATION);
        }
        if (c != null && c.getPlaybackState() != null) {
            position = c.getPlaybackState().getPosition();
        }
        if (now == null) {
            playerTitle.setText("Ничего не играет");
            playerSub.setText(hasNotificationAccess()
                    ? "Включите трек в VK Музыке"
                    : "Включите доступ к уведомлениям в Настройках");
        } else {
            playerTitle.setText(now.title);
            playerSub.setText(now.artist + " · VK Музыка");
        }
        playButton.setText(isPlaying() ? "❚❚" : "▶");
        if (duration > 0 && !seekFromUser) {
            seekBar.setProgress((int) (position * 1000 / duration));
        }
        timeLabel.setText(fmtTime(position) + " / " + fmtTime(duration));
    }

    String fmtTime(long ms) {
        long sec = Math.max(0, ms / 1000);
        return String.format(Locale.ROOT, "%d:%02d", sec / 60, sec % 60);
    }

    String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    // ---------- Плейлисты ----------
    void renderPlaylists() {
        if (openPlaylist >= 0 && openPlaylist < playlists.size()) {
            Playlist p = playlists.get(openPlaylist);
            Button back = new Button(this);
            back.setText("‹ Все плейлисты");
            back.setAllCaps(false);
            back.setTextColor(LILAC);
            back.setBackground(rounded(Color.argb(0, 255, 255, 255), 12));
            back.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            back.setOnClickListener(v -> { openPlaylist = -1; renderContent(); });
            content.addView(back);

            TextView cover = text(p.name, 20, Color.WHITE, true);
            cover.setGravity(Gravity.BOTTOM | Gravity.START);
            cover.setPadding(dp(16), dp(16), dp(16), dp(16));
            cover.setBackground(gradient());
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(140));
            cp.setMargins(0, dp(8), 0, dp(10));
            cover.setLayoutParams(cp);
            content.addView(cover);
            content.addView(text("Треков: " + p.tracks.size()
                    + " · нажатие открывает трек в VK", 12, MUTED, false));

            if (p.tracks.isEmpty()) {
                content.addView(text("Пока пусто.", 13, MUTED, false));
            }
            for (Track t : p.tracks) content.addView(trackRow(t));

            content.addView(plainButton("+ Добавить играющий сейчас трек", v -> {
                Track now = currentTrack();
                if (now == null) {
                    Toast.makeText(this, "Сейчас ничего не играет",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                p.tracks.add(now);
                savePlaylists();
                renderContent();
            }));
            content.addView(plainButton("+ Добавить трек вручную",
                    v -> showAddTrackDialog(p)));
            return;
        }

        Button newPl = new Button(this);
        newPl.setText("+ Новый плейлист");
        newPl.setAllCaps(false);
        newPl.setTextSize(15);
        newPl.setTypeface(Typeface.DEFAULT_BOLD);
        newPl.setTextColor(LILAC);
        newPl.setBackground(rounded(Color.argb(120, 44, 39, 28), 999));
        newPl.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams np = matchWrap();
        np.setMargins(0, dp(12), 0, dp(4));
        newPl.setLayoutParams(np);
        newPl.setOnClickListener(v -> showCreatePlaylistDialog());
        content.addView(newPl);

        content.addView(sectionTitle("Мои плейлисты"));
        if (playlists.isEmpty()) {
            content.addView(text("Своих плейлистов пока нет.", 13, MUTED, false));
        }
        for (int i = 0; i < playlists.size(); i++) {
            final int index = i;
            Playlist p = playlists.get(i);
            LinearLayout card = row();
            card.setBackground(rounded(CARD, 24));
            card.setPadding(dp(12), dp(12), dp(12), dp(12));
            LinearLayout.LayoutParams pp = matchWrap();
            pp.setMargins(0, 0, 0, dp(10));
            card.setLayoutParams(pp);
            card.setClickable(true);
            card.setOnClickListener(v -> { openPlaylist = index; renderContent(); });
            card.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this)
                        .setTitle("Удалить плейлист «" + p.name + "»?")
                        .setPositiveButton("Удалить", (d, w) -> {
                            playlists.remove(index);
                            savePlaylists();
                            renderContent();
                        })
                        .setNegativeButton("Отмена", null)
                        .show();
                return true;
            });
            TextView cover = text(p.name.substring(0, 1), 16, Color.WHITE, true);
            cover.setGravity(Gravity.CENTER);
            cover.setBackground(gradient());
            card.addView(cover, new LinearLayout.LayoutParams(dp(54), dp(54)));
            LinearLayout texts = column();
            texts.setPadding(dp(12), 0, dp(8), 0);
            texts.addView(text(p.name, 15, TEXT, true));
            texts.addView(text("Треков: " + p.tracks.size(), 12, MUTED, false));
            card.addView(texts, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            card.addView(text("›", 20, MUTED, false));
            content.addView(card);
        }
    }

    View trackRow(Track t) {
        LinearLayout r = row();
        r.setPadding(dp(4), dp(10), dp(4), dp(10));
        r.setClickable(true);
        r.setOnClickListener(v -> openVkSearch(t.artist + " " + t.title));
        TextView logo = text("VK", 13, Color.WHITE, true);
        logo.setGravity(Gravity.CENTER);
        logo.setBackground(rounded(VK_BLUE, 12));
        r.addView(logo, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout texts = column();
        texts.setPadding(dp(12), 0, dp(8), 0);
        texts.addView(text(t.title, 14, TEXT, false));
        texts.addView(text(t.artist, 12, MUTED, false));
        r.addView(texts, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return r;
    }

    void showCreatePlaylistDialog() {
        EditText input = new EditText(this);
        input.setHint("Название, например «В дорогу»");
        input.setSingleLine(true);
        new AlertDialog.Builder(this)
                .setTitle("Новый плейлист")
                .setView(input)
                .setPositiveButton("Создать", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) name = "Новый плейлист";
                    playlists.add(0, new Playlist(name));
                    savePlaylists();
                    openPlaylist = 0;
                    renderContent();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    void showAddTrackDialog(Playlist p) {
        LinearLayout box = column();
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText title = new EditText(this);
        title.setHint("Название трека");
        title.setSingleLine(true);
        EditText artist = new EditText(this);
        artist.setHint("Исполнитель");
        artist.setSingleLine(true);
        box.addView(title);
        box.addView(artist);
        new AlertDialog.Builder(this)
                .setTitle("Добавить трек")
                .setView(box)
                .setPositiveButton("Добавить", (d, w) -> {
                    String t = title.getText().toString().trim();
                    if (t.isEmpty()) return;
                    p.tracks.add(new Track(t, artist.getText().toString().trim()));
                    savePlaylists();
                    renderContent();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    // ---------- Устройства / Bluetooth ----------
    void renderDevices() {
        content.addView(sectionTitle("Куда играет звук"));
        content.addView(text(currentOutputDescription(), 14, TEXT, true));
        content.addView(text(
                "Телефон сам направляет звук VK Музыки на подключённую "
                + "Bluetooth-колонку или машину. Сопрягите устройство "
                + "в настройках Bluetooth и подключите его.",
                12, MUTED, false));

        content.addView(sectionTitle("Сопряжённые Bluetooth-устройства"));
        List<String> names = pairedBluetoothNames();
        if (names == null) {
            content.addView(text(
                    "Нужно разрешение на Bluetooth, чтобы показать колонку и машину.",
                    13, MUTED, false));
            content.addView(bigGradientButton("Разрешить Bluetooth",
                    v -> requestBluetooth()));
        } else if (names.isEmpty()) {
            content.addView(text("Сопряжённых устройств пока нет.", 13, MUTED, false));
        } else {
            for (String name : names) {
                LinearLayout card = row();
                card.setBackground(rounded(CARD, 24));
                card.setPadding(dp(14), dp(14), dp(14), dp(14));
                LinearLayout.LayoutParams pp = matchWrap();
                pp.setMargins(0, 0, 0, dp(10));
                card.setLayoutParams(pp);
                TextView logo = text(name.substring(0, 1), 15, Color.WHITE, true);
                logo.setGravity(Gravity.CENTER);
                logo.setBackground(rounded(ACCENT, 12));
                card.addView(logo, new LinearLayout.LayoutParams(dp(40), dp(40)));
                LinearLayout texts = column();
                texts.setPadding(dp(12), 0, 0, 0);
                texts.addView(text(name, 15, TEXT, true));
                texts.addView(text("Bluetooth · сопряжено", 12, MUTED, false));
                card.addView(texts);
                content.addView(card);
            }
        }

        content.addView(plainButton("Открыть настройки Bluetooth", v -> {
            try {
                startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
            } catch (Exception e) {
                Toast.makeText(this, "Не удалось открыть настройки",
                        Toast.LENGTH_SHORT).show();
            }
        }));
        content.addView(plainButton("Обновить список устройств",
                v -> renderContent()));
    }

    String currentOutputDescription() {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            AudioDeviceInfo[] devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            for (AudioDeviceInfo d : devices) {
                int type = d.getType();
                if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                        || type == AudioDeviceInfo.TYPE_BLE_HEADSET
                        || type == AudioDeviceInfo.TYPE_BLE_SPEAKER) {
                    CharSequence name = d.getProductName();
                    return "Сейчас играет на: "
                            + (name == null ? "Bluetooth-устройство" : name);
                }
            }
            for (AudioDeviceInfo d : devices) {
                if (d.getType() == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                        || d.getType() == AudioDeviceInfo.TYPE_WIRED_HEADSET
                        || d.getType() == AudioDeviceInfo.TYPE_USB_HEADSET) {
                    return "Сейчас играет на: наушники";
                }
            }
        } catch (Exception ignored) {}
        return "Сейчас играет на: телефон";
    }

    List<String> pairedBluetoothNames() {
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                        != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        List<String> names = new ArrayList<>();
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) return names;
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    String name = d.getName();
                    names.add(name == null ? d.getAddress() : name);
                }
            }
        } catch (SecurityException e) {
            return null;
        }
        return names;
    }

    void requestBluetooth() {
        if (Build.VERSION.SDK_INT >= 31) {
            requestPermissions(
                    new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQ_BT);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BT) renderContent();
    }

    // ---------- Настройки ----------
    void renderSettings() {
        content.addView(sectionTitle("VK Музыка"));
        content.addView(text(hasNotificationAccess()
                ? "Доступ к уведомлениям включён: Music Hub видит трек из VK "
                        + "и управляет воспроизведением."
                : "Доступ к уведомлениям выключен. Включите его, чтобы Music Hub "
                        + "видел трек из VK Музыки и управлял им. Пароль от VK "
                        + "приложению не нужен.",
                13, TEXT, false));
        content.addView(plainButton("Открыть VK Музыку", v -> openVkMusic()));
        content.addView(plainButton("Доступ к уведомлениям",
                v -> openNotificationAccessSettings()));

        content.addView(sectionTitle("Обновления"));
        boolean autoUpdate = prefs.getBoolean("autoUpdate", true);
        content.addView(text("Текущая версия: " + currentVersionName()
                + " (" + currentVersionCode() + ")", 14, TEXT, true));
        content.addView(text(
                "Обновления берутся из вашего репозитория GitHub "
                + "dontych/music-hub. Приложение само проверяет новую версию "
                + "при запуске и устанавливает её поверх текущей.",
                12, MUTED, false));
        content.addView(plainButton(
                "Автообновление: " + (autoUpdate ? "включено" : "выключено"), v -> {
                    prefs.edit().putBoolean("autoUpdate", !autoUpdate).apply();
                    renderContent();
                }));

        EditText updateUrlInput = new EditText(this);
        updateUrlInput.setHint("Адрес файла обновлений (https://…/version.json)");
        updateUrlInput.setHintTextColor(MUTED);
        updateUrlInput.setTextColor(TEXT);
        updateUrlInput.setSingleLine(true);
        updateUrlInput.setText(prefs.getString("updateManifestUrl", DEFAULT_UPDATE_URL));
        updateUrlInput.setBackground(rounded(CARD, 14));
        updateUrlInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams uup = matchWrap();
        uup.setMargins(0, dp(12), 0, dp(2));
        updateUrlInput.setLayoutParams(uup);
        content.addView(updateUrlInput);
        content.addView(plainButton("Сохранить адрес обновлений", v -> {
            prefs.edit().putString("updateManifestUrl",
                    updateUrlInput.getText().toString().trim()).apply();
            Toast.makeText(this, "Адрес обновлений сохранён", Toast.LENGTH_SHORT).show();
        }));
        content.addView(bigGradientButton("Проверить обновления сейчас",
                v -> checkForUpdates(true)));

        content.addView(sectionTitle("Приложение"));
        content.addView(plainButton("Настройки Bluetooth", v -> {
            try {
                startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
            } catch (Exception ignored) {}
        }));
        content.addView(plainButton("Стереть все данные приложения", v ->
                new AlertDialog.Builder(this)
                        .setTitle("Стереть все данные?")
                        .setMessage("Свои плейлисты и настройки будут удалены.")
                        .setPositiveButton("Стереть", (d, w) -> {
                            prefs.edit().clear().apply();
                            prefs.edit().putString(
                                    "updateManifestUrl", DEFAULT_UPDATE_URL).apply();
                            playlists.clear();
                            updatePlayerBar();
                            renderContent();
                        })
                        .setNegativeButton("Отмена", null)
                        .show()));
        TextView about = text("Music Hub, версия " + currentVersionName()
                + "\nГлавный сервис VK Музыка", 12, MUTED, false);
        about.setPadding(0, dp(16), 0, 0);
        content.addView(about);
    }
    // ============================================================
    //  Автообновление
    //  Манифест version.json: {"versionCode":4,"versionName":"0.4",
    //  "apkUrl":"https://…/music-hub.apk","notes":"Что нового"}
    // ============================================================
    int currentVersionCode() {
        try {
            return (int) getPackageManager()
                    .getPackageInfo(getPackageName(), 0).getLongVersionCode();
        } catch (Exception e) {
            return 0;
        }
    }

    String currentVersionName() {
        try {
            String name = getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
            return name == null ? "" : name;
        } catch (Exception e) {
            return "";
        }
    }

    void checkForUpdates(boolean manual) {
        String manifestUrl = prefs.getString("updateManifestUrl", "").trim();
        if (manifestUrl.isEmpty()) {
            if (manual) {
                new AlertDialog.Builder(this)
                        .setTitle("Нужен адрес обновлений")
                        .setMessage("Автообновление уже встроено, но приложению нужен "
                                + "постоянный адрес в интернете, где лежат файл "
                                + "version.json и новый APK. Вставьте адрес "
                                + "version.json в Настройках.")
                        .setPositiveButton("Понятно", null)
                        .show();
            }
            return;
        }
        if (!manifestUrl.startsWith("https://")) {
            if (manual) Toast.makeText(this,
                    "Адрес обновлений должен начинаться с https://",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (manual) Toast.makeText(this, "Проверяем обновления…",
                Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String body = httpGet(manifestUrl);
            handler.post(() -> {
                if (body == null) {
                    if (manual) Toast.makeText(this,
                            "Не удалось проверить обновления",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                try {
                    JSONObject o = new JSONObject(body);
                    int newCode = o.optInt("versionCode", 0);
                    String newName = o.optString("versionName", "");
                    String apkUrl = o.optString("apkUrl", "");
                    String notes = o.optString("notes", "");
                    if (newCode > currentVersionCode() && apkUrl.startsWith("https://")) {
                        new AlertDialog.Builder(this)
                                .setTitle("Доступна версия " + newName)
                                .setMessage(notes.isEmpty()
                                        ? "Скачать и установить обновление?"
                                        : notes)
                                .setPositiveButton("Обновить",
                                        (d, w) -> downloadAndInstallUpdate(apkUrl, newName))
                                .setNegativeButton("Позже", null)
                                .show();
                    } else if (manual) {
                        Toast.makeText(this, "У вас последняя версия",
                                Toast.LENGTH_SHORT).show();
                    }
                } catch (Exception e) {
                    if (manual) Toast.makeText(this,
                            "Файл обновлений повреждён", Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    String readBody(HttpURLConnection conn, int status) {
        try {
            InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) return "";
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) sb.append(line);
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    String httpGet(String url) {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(15000);
            int status = conn.getResponseCode();
            if (status != 200) return null;
            return readBody(conn, status);
        } catch (Exception e) {
            return null;
        }
    }

    void downloadAndInstallUpdate(String apkUrl, String versionName) {
        if (Build.VERSION.SDK_INT >= 26
                && !getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(this)
                    .setTitle("Разрешите установку обновлений")
                    .setMessage("Android просит один раз разрешить Music Hub "
                            + "устанавливать обновления. Включите разрешение "
                            + "и нажмите «Проверить обновления» ещё раз.")
                    .setPositiveButton("Открыть разрешение", (d, w) -> {
                        try {
                            startActivity(new Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + getPackageName())));
                        } catch (Exception ignored) {}
                    })
                    .setNegativeButton("Отмена", null)
                    .show();
            return;
        }
        Toast.makeText(this, "Скачиваем версию " + versionName + "…",
                Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                File apk = new File(getCacheDir(), "music-hub-update.apk");
                HttpURLConnection conn = (HttpURLConnection)
                        new URL(apkUrl).openConnection();
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(60000);
                if (conn.getResponseCode() != 200) throw new Exception("HTTP");
                if (apkUrl.endsWith(".b64")) {
                    // В репозитории GitHub APK хранится текстом base64.
                    ByteArrayOutputStream collected = new ByteArrayOutputStream();
                    try (InputStream in = conn.getInputStream()) {
                        byte[] buffer = new byte[16384];
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            collected.write(buffer, 0, read);
                        }
                    }
                    byte[] decoded = Base64.decode(
                            collected.toByteArray(), Base64.DEFAULT);
                    try (FileOutputStream out = new FileOutputStream(apk)) {
                        out.write(decoded);
                    }
                } else {
                    try (InputStream in = conn.getInputStream();
                         FileOutputStream out = new FileOutputStream(apk)) {
                        byte[] buffer = new byte[16384];
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            out.write(buffer, 0, read);
                        }
                    }
                }
                handler.post(() -> installUpdate(apk));
            } catch (Exception e) {
                handler.post(() -> Toast.makeText(this,
                        "Не удалось скачать обновление", Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    void installUpdate(File apk) {
        try {
            PackageInstaller installer = getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(getPackageName());
            if (Build.VERSION.SDK_INT >= 31) {
                // Тихое самообновление, если Android разрешит;
                // иначе придёт экран подтверждения.
                params.setRequireUserAction(
                        PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
            }
            int sessionId = installer.createSession(params);
            try (PackageInstaller.Session session = installer.openSession(sessionId)) {
                try (OutputStream out = session.openWrite(
                        "music-hub.apk", 0, apk.length());
                     FileInputStream in = new FileInputStream(apk)) {
                    byte[] buffer = new byte[16384];
                    int read;
                    while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                    session.fsync(out);
                }
                Intent statusIntent = new Intent(this, UpdateReceiver.class);
                PendingIntent pending = PendingIntent.getBroadcast(this, sessionId,
                        statusIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                session.commit(pending.getIntentSender());
            }
        } catch (Exception e) {
            Toast.makeText(this, "Не удалось начать установку обновления",
                    Toast.LENGTH_LONG).show();
        }
    }
}

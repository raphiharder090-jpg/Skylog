package com.example.planelog;

import static android.graphics.Color.parseColor;

import android.animation.Animator;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.exifinterface.media.ExifInterface;
import androidx.viewpager.widget.PagerAdapter;
import androidx.viewpager.widget.ViewPager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    // --- DATEN ---
    private List<PlaneEntry> myCollection = new ArrayList<>();
    private Map<String, CsvPlane> planeDatabase = new HashMap<>();
    private Map<String, double[]> airportCoordinates = new HashMap<>();
    private Set<Integer> likedPostIds = new HashSet<>();

    // --- UI KOMPONENTEN ---
    private ViewPager viewPager;
    private LinearLayout bottomNav;
    private TextView headerTitle;
    private TextView headerSubtitle;
    private LinearLayout mainRootLayout;
    private FrameLayout headerView;
    private FrameLayout rootContainer;
    private WebView mapView;
    private boolean isMapLoaded = false;

    // --- EINSTELLUNGEN ---
    private String colorPrimary = "#0F172A";
    private String colorAccent = "#0099FF";
    private boolean isDarkMode = true;
    private String pilotName = "Captain";
    // Standardmäßig lokal, kann aber in den Einstellungen mit ngrok-URL überschrieben werden
    private String serverIp = "unparcelled-maliah-nonatomically.ngrok-fre/";
    private int mapStyleIndex = 0;

    private ExecutorService imageExecutor = Executors.newFixedThreadPool(4);
    private ExecutorService networkExecutor = Executors.newSingleThreadExecutor();

    private final String[] NAV_ITEMS = {"KARTE", "LOGBUCH", "SUCHE", "GALERIE", "COMMUNITY", "SYSTEM"};

    private static final int PICK_IMAGE = 1;
    private Uri selectedImageUri = null;
    private ImageView currentPreviewImage;
    private EditText currentInDate;
    private EditText inCountryDisplay;

    // Status
    private String currentAlbumTail = null;
    private LinearLayout galleryContentContainer;
    private LinearLayout communityFeedContainer;
    private boolean isCommunityLoading = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        initAirportCoordinates();
        loadSettings();
        loadJsonData();
        loadCollectionFromStorage();

        Window w = getWindow();
        w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

        rootContainer = new FrameLayout(this);
        rootContainer.setLayoutParams(new ViewGroup.LayoutParams(-1, -1));

        mainRootLayout = new LinearLayout(this);
        mainRootLayout.setOrientation(LinearLayout.VERTICAL);
        mainRootLayout.setLayoutParams(new ViewGroup.LayoutParams(-1, -1));

        createHeader();

        viewPager = new ViewPager(this);
        viewPager.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1.0f));
        viewPager.setAdapter(new MainPagerAdapter());
        viewPager.setOffscreenPageLimit(5);
        mainRootLayout.addView(viewPager);

        createBottomNav();

        viewPager.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override
            public void onPageSelected(int position) {
                updateNavUI(position);
                animateHeaderSubtitle(NAV_ITEMS[position]);
                if (position == 0 && isMapLoaded) refreshMapPins();
                if (position == 3) { currentAlbumTail = null; updateGalleryView(); }
                if (position == 4) refreshCommunityFeed();
                hideKeyboard();
            }
        });

        rootContainer.addView(mainRootLayout);
        startPremiumIntroAnimation();
        setContentView(rootContainer);
        refreshUI();

        viewPager.setCurrentItem(1);
        updateNavUI(1);
        headerSubtitle.setText(NAV_ITEMS[1]);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_IMAGE && resultCode == Activity.RESULT_OK && data != null) {
            selectedImageUri = data.getData();
            if (selectedImageUri != null) {
                try {
                    getContentResolver().takePersistableUriPermission(selectedImageUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);

                    // DATUM AUS EXIF LESEN
                    try (InputStream inputStream = getContentResolver().openInputStream(selectedImageUri)) {
                        if (inputStream != null) {
                            ExifInterface exif = new ExifInterface(inputStream);
                            String dateString = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
                            if (dateString != null && !dateString.isEmpty()) {
                                SimpleDateFormat exifFormat = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.getDefault());
                                SimpleDateFormat appFormat = new SimpleDateFormat("yyyy.MM.dd", Locale.getDefault());
                                try {
                                    Date date = exifFormat.parse(dateString);
                                    if (date != null) {
                                        String formattedDate = appFormat.format(date);
                                        if (currentInDate != null) {
                                            currentInDate.setText(formattedDate);
                                            Toast.makeText(this, "Datum aus Foto übernommen! 📅", Toast.LENGTH_SHORT).show();
                                        }
                                    }
                                } catch (Exception e) {
                                    if(dateString.length() >= 10) {
                                        String rawDate = dateString.substring(0, 10).replace(":", ".");
                                        currentInDate.setText(rawDate);
                                    }
                                }
                            }
                        }
                    }

                } catch (Exception e) { e.printStackTrace(); }

                if (currentPreviewImage != null) {
                    currentPreviewImage.setImageURI(selectedImageUri);
                    currentPreviewImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
                }
            }
        }
    }

    private void createBottomNav() {
        bottomNav = new LinearLayout(this);
        bottomNav.setOrientation(LinearLayout.HORIZONTAL);
        bottomNav.setPadding(20, 30, 20, 60);
        bottomNav.setGravity(Gravity.CENTER);
        mainRootLayout.addView(bottomNav);
    }

    private void updateNavUI(int selectedIndex) {
        if (bottomNav == null) return;
        bottomNav.removeAllViews();
        for (int i = 0; i < NAV_ITEMS.length; i++) {
            final int pos = i;
            TextView b = new TextView(this);
            b.setText(NAV_ITEMS[i]);
            b.setGravity(Gravity.CENTER);
            b.setPadding(0, 20, 0, 20);
            b.setTextSize(8);
            b.setLetterSpacing(0.05f);
            b.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMargins(2, 0, 2, 0);
            b.setLayoutParams(lp);

            if (i == selectedIndex) {
                b.setTextColor(parseColor(colorAccent));
                GradientDrawable indicator = new GradientDrawable();
                indicator.setCornerRadius(100);
                indicator.setColor(parseColor(isDarkMode ? "#1E293B" : "#F1F5F9"));
                indicator.setStroke(2, parseColor(colorAccent));
                b.setBackground(indicator);
            } else {
                b.setTextColor(parseColor("#64748B"));
                b.setBackground(null);
            }
            b.setOnClickListener(v -> viewPager.setCurrentItem(pos, true));
            bottomNav.addView(b);
        }
    }

    // --- NETZWERK LOGIK & URL HANDLING ---

    /**
     * Diese Methode entscheidet intelligent, ob eine lokale IP oder eine ngrok URL verwendet wird.
     */
    private String getServerUrl(String endpoint) {
        String base = serverIp.trim();
        // Wenn der User "http" eingibt (z.B. ngrok), nutzen wir es direkt
        if (base.startsWith("ghttpt")) {
            // Slash am Ende entfernen, falls vorhanden
            if (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            return base + endpoint;
        }
        // Sonst: Wir gehen von lokaler IP aus und hängen Port 3000 an
        else {
            return "https://" + base + endpoint;
        }
    }

    private void uploadPostToServer(String tail, String aircraft, String loc, Uri imageUri) {
        networkExecutor.execute(() -> {
            try {
                String imageBase64 = "";
                if (imageUri != null) {
                    try {
                        InputStream is = getContentResolver().openInputStream(imageUri);
                        BitmapFactory.Options options = new BitmapFactory.Options();
                        options.inSampleSize = 2;
                        Bitmap bitmap = BitmapFactory.decodeStream(is, null, options);
                        is.close();
                        if (bitmap != null) {
                            ByteArrayOutputStream baos = new ByteArrayOutputStream();
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 60, baos);
                            imageBase64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
                        }
                    } catch (Exception e) { e.printStackTrace(); }
                }

                // HIER: Neue URL Logik
                URL url = new URL(getServerUrl("/posts"));
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setDoOutput(true);

                JSONObject json = new JSONObject();
                json.put("user", pilotName);
                json.put("tail", tail);
                json.put("aircraft", aircraft);
                json.put("loc", loc);
                json.put("image", imageBase64);

                try(OutputStream os = conn.getOutputStream()) {
                    byte[] input = json.toString().getBytes(StandardCharsets.UTF_8);
                    os.write(input, 0, input.length);
                }

                if (conn.getResponseCode() == 200) {
                    refreshCommunityFeed();
                }
            } catch (Exception e) {
                e.printStackTrace();
                new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(MainActivity.this, "Upload Fehler: Prüfe Server!", Toast.LENGTH_LONG).show());
            }
        });
    }

    // --- GEFIXT: POST LÖSCHEN ---
    private void deletePostFromServer(String tail) {
        networkExecutor.execute(() -> {
            try {
                // 1. Erst alle Posts holen, um die ID zu finden (da wir lokal nur die Tail speichern)
                URL urlGet = new URL(getServerUrl("/posts"));
                HttpURLConnection connGet = (HttpURLConnection) urlGet.openConnection();
                connGet.setRequestMethod("GET");
                connGet.setConnectTimeout(3000);

                int idToDelete = -1;

                if (connGet.getResponseCode() == 200) {
                    InputStream is = connGet.getInputStream();
                    BufferedReader br = new BufferedReader(new InputStreamReader(is));
                    StringBuilder response = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) response.append(line);

                    JSONArray arr = new JSONArray(response.toString());
                    // Suche nach dem Post, der diesem User gehört UND die gleiche Kennung hat
                    for(int i=0; i<arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        if (o.optString("user").equals(pilotName) &&
                                o.optString("tail").equals(tail)) {
                            idToDelete = o.optInt("id");
                            break;
                        }
                    }
                }

                // 2. Wenn eine ID gefunden wurde, sende den DELETE Befehl
                if (idToDelete != -1) {
                    URL urlDel = new URL(getServerUrl("/posts/" + idToDelete));
                    HttpURLConnection connDel = (HttpURLConnection) urlDel.openConnection();
                    connDel.setRequestMethod("DELETE");

                    int code = connDel.getResponseCode();
                    new Handler(Looper.getMainLooper()).post(() -> {
                        if (code == 200) {
                            Toast.makeText(MainActivity.this, "Vom Server gelöscht 🗑️", Toast.LENGTH_SHORT).show();
                            refreshCommunityFeed();
                        }
                    });
                } else {
                    new Handler(Looper.getMainLooper()).post(() ->
                            Toast.makeText(MainActivity.this, "Post auf Server nicht gefunden (vielleicht schon weg?)", Toast.LENGTH_SHORT).show()
                    );
                }

            } catch (Exception e) {
                e.printStackTrace();
            }
        });
    }

    private void sendLikeToServer(int postId) {
        networkExecutor.execute(() -> {
            try {
                URL url = new URL(getServerUrl("/like"));
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setDoOutput(true);
                JSONObject json = new JSONObject();
                json.put("id", postId);
                try(OutputStream os = conn.getOutputStream()) {
                    byte[] input = json.toString().getBytes(StandardCharsets.UTF_8);
                    os.write(input, 0, input.length);
                }
                conn.getResponseCode();
            } catch (Exception e) { e.printStackTrace(); }
        });
    }

    private void testServerConnection() {
        networkExecutor.execute(() -> {
            try {
                URL url = new URL(getServerUrl("/posts"));
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(3000);
                int code = conn.getResponseCode();
                new Handler(Looper.getMainLooper()).post(() ->
                        Toast.makeText(MainActivity.this, code == 200 ? "Verbunden! ✅" : "Fehler: " + code, Toast.LENGTH_LONG).show()
                );
            } catch (Exception e) {
                new Handler(Looper.getMainLooper()).post(() ->
                        Toast.makeText(MainActivity.this, "Verbindung fehlgeschlagen ❌", Toast.LENGTH_LONG).show()
                );
            }
        });
    }

    private void refreshCommunityFeed() {
        if(isCommunityLoading) return;
        isCommunityLoading = true;
        networkExecutor.execute(() -> {
            try {
                URL url = new URL(getServerUrl("/posts"));
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(5000); // Etwas mehr Zeit für ngrok

                if(conn.getResponseCode() == 200) {
                    InputStream is = conn.getInputStream();
                    BufferedReader br = new BufferedReader(new InputStreamReader(is));
                    StringBuilder response = new StringBuilder();
                    String line;
                    while((line = br.readLine()) != null) response.append(line);

                    JSONArray arr = new JSONArray(response.toString());
                    List<SocialEntry> onlinePosts = new ArrayList<>();

                    for(int i=0; i<arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        onlinePosts.add(new SocialEntry(
                                o.optInt("id"),
                                o.optString("user"),
                                o.optString("aircraft"),
                                o.optString("tail"),
                                o.optInt("likes"),
                                o.optString("loc"),
                                o.optString("image")
                        ));
                    }
                    new Handler(Looper.getMainLooper()).post(() -> {
                        renderCommunityList(onlinePosts);
                        isCommunityLoading = false;
                    });
                } else {
                    new Handler(Looper.getMainLooper()).post(() -> isCommunityLoading = false);
                }
            } catch (Exception e) {
                e.printStackTrace();
                new Handler(Looper.getMainLooper()).post(() -> isCommunityLoading = false);
            }
        });
    }

    private void renderCommunityList(List<SocialEntry> posts) {
        if(communityFeedContainer == null) return;
        communityFeedContainer.removeAllViews();
        if(posts.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText("Keine Posts gefunden oder offline.");
            tv.setTextColor(Color.GRAY);
            tv.setGravity(Gravity.CENTER);
            communityFeedContainer.addView(tv);
        }
        for(int i = posts.size() - 1; i >= 0; i--) {
            communityFeedContainer.addView(createSocialCard(posts.get(i)));
        }
    }

    private View createSocialCard(SocialEntry s) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(30);
        shape.setColor(isDarkMode ? parseColor("#1E293B") : Color.WHITE);
        if(isDarkMode) shape.setStroke(1, parseColor("#334155"));
        card.setBackground(shape);

        LinearLayout head = new LinearLayout(this);
        head.setPadding(40, 30, 40, 20);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView user = new TextView(this);
        user.setText(s.userName);
        user.setTextColor(parseColor(colorAccent));
        user.setTypeface(null, Typeface.BOLD);
        user.setTextSize(14);
        TextView loc = new TextView(this);
        loc.setText(" @ " + s.location);
        loc.setTextColor(parseColor("#64748B"));
        loc.setTextSize(12);
        head.addView(user);
        head.addView(loc);
        card.addView(head);

        if (s.imageBase64 != null && !s.imageBase64.isEmpty()) {
            ImageView img = new ImageView(this);
            img.setLayoutParams(new LinearLayout.LayoutParams(-1, 500));
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            imageExecutor.execute(() -> {
                try {
                    byte[] decodedString = Base64.decode(s.imageBase64, Base64.DEFAULT);
                    Bitmap decodedByte = BitmapFactory.decodeByteArray(decodedString, 0, decodedString.length);
                    final Bitmap finalBitmap = decodedByte;
                    new Handler(Looper.getMainLooper()).post(() -> {
                        img.setImageBitmap(finalBitmap);
                        img.setOnClickListener(v -> showImageFullScreen(finalBitmap));
                    });
                } catch (Exception e) {}
            });
            card.addView(img);
        }

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(40, 20, 40, 30);
        TextView content = new TextView(this);
        content.setText(s.tail + "  •  " + s.aircraft);
        content.setTextColor(isDarkMode ? Color.WHITE : Color.BLACK);
        content.setTextSize(16);
        content.setTypeface(null, Typeface.BOLD);
        info.addView(content);

        LinearLayout foot = new LinearLayout(this);
        foot.setGravity(Gravity.RIGHT);
        foot.setPadding(0, 15, 0, 0);

        TextView heart = new TextView(this);
        boolean isLiked = likedPostIds.contains(s.id);
        heart.setText((isLiked ? "Gefällt dir ❤ " : "Gefällt mir ♡ ") + s.likes);
        heart.setTextColor(Color.WHITE);
        heart.setTextSize(14);
        heart.setTypeface(null, Typeface.BOLD);
        heart.setPadding(40, 20, 40, 20);

        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setCornerRadius(20);
        btnBg.setColor(isLiked ? parseColor("#EF4444") : parseColor("#64748B"));
        heart.setBackground(btnBg);

        heart.setOnClickListener(v -> {
            if (likedPostIds.contains(s.id)) {
                s.likes--;
                likedPostIds.remove(s.id);
                heart.setText("Gefällt mir ♡ " + s.likes);
                ((GradientDrawable) heart.getBackground()).setColor(parseColor("#64748B"));
            } else {
                s.likes++;
                likedPostIds.add(s.id);
                heart.setText("Gefällt dir ❤ " + s.likes);
                ((GradientDrawable) heart.getBackground()).setColor(parseColor("#EF4444"));
                sendLikeToServer(s.id);
            }
            ObjectAnimator scaleX = ObjectAnimator.ofFloat(heart, "scaleX", 1f, 1.2f, 1f);
            ObjectAnimator scaleY = ObjectAnimator.ofFloat(heart, "scaleY", 1f, 1.2f, 1f);
            AnimatorSet set = new AnimatorSet();
            set.play(scaleX).with(scaleY);
            set.setDuration(300);
            set.start();
        });

        foot.addView(heart);
        info.addView(foot);
        card.addView(info);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, 50);
        card.setLayoutParams(lp);
        return card;
    }

    private void showImageFullScreen(Bitmap b) {
        if(b == null) return;
        Dialog d = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout l = new FrameLayout(this);
        l.setBackgroundColor(Color.BLACK);
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(b);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        l.addView(iv, new FrameLayout.LayoutParams(-1,-1));
        TextView close = new TextView(this);
        close.setText("✕ SCHLIESSEN");
        close.setTextColor(Color.WHITE);
        close.setBackgroundColor(parseColor("#80000000"));
        close.setPadding(40, 60, 40, 40);
        close.setTextSize(12);
        close.setGravity(Gravity.CENTER);
        close.setOnClickListener(v -> d.dismiss());
        l.addView(close, new FrameLayout.LayoutParams(-1, -2));
        d.setContentView(l);
        d.show();
    }

    private class MainPagerAdapter extends PagerAdapter {
        @Override public int getCount() { return NAV_ITEMS.length; }
        @Override public boolean isViewFromObject(View view, Object object) { return view == object; }
        @Override public int getItemPosition(Object object) { return POSITION_NONE; }
        @Override
        public Object instantiateItem(ViewGroup container, int position) {
            View view;
            switch (position) {
                case 0: view = createMapScreen(); break;
                case 1: view = createAddScreen(); break;
                case 2: view = createSearchScreen(); break;
                case 3: view = createGalleryScreen(); break;
                case 4: view = createCommunityScreen(); break;
                default: view = createSettingsScreen(); break;
            }
            container.addView(view);
            return view;
        }
        @Override public void destroyItem(ViewGroup container, int position, Object object) { container.removeView((View) object); }
    }

    private View createAddScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(60, 20, 60, 120);

        layout.addView(createSectionHeader("NEUE SICHTUNG"));

        FrameLayout photoFrame = new FrameLayout(this);
        GradientDrawable photoShape = new GradientDrawable();
        photoShape.setCornerRadius(40);
        photoShape.setColor(isDarkMode ? parseColor("#1E293B") : Color.WHITE);
        if(isDarkMode) photoShape.setStroke(2, parseColor("#334155"));
        photoFrame.setBackground(photoShape);
        LinearLayout.LayoutParams frameLp = new LinearLayout.LayoutParams(-1, 550);
        frameLp.setMargins(10, 10, 10, 40);
        photoFrame.setLayoutParams(frameLp);

        currentPreviewImage = new ImageView(this);
        currentPreviewImage.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        currentPreviewImage.setClipToOutline(true);
        photoFrame.addView(currentPreviewImage);

        TextView photoHint = new TextView(this);
        photoHint.setText("📷 FOTO HINZUFÜGEN");
        photoHint.setTextColor(parseColor(colorAccent));
        photoHint.setGravity(Gravity.CENTER);
        photoFrame.addView(photoHint, new FrameLayout.LayoutParams(-1,-1));

        photoFrame.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            startActivityForResult(intent, PICK_IMAGE);
        });
        layout.addView(photoFrame);

        final EditText inTail = createStyledInput(layout, "REGISTRIERUNG", "D-AIHT");
        inCountryDisplay = createStyledInput(layout, "LAND", "Automatisch");
        inCountryDisplay.setFocusable(false);
        final EditText inAirline = createStyledInput(layout, "AIRLINE", "Lufthansa");
        final EditText inType = createStyledInput(layout, "FLUGZEUGTYP", "A340-600");
        final EditText inMsn = createStyledInput(layout, "MSN", "12345");
        final EditText inLocation = createStyledInput(layout, "STANDORT (ICAO)", "EDDH");
        currentInDate = createStyledInput(layout, "DATUM", "YYYY.MM.DD");

        inTail.addTextChangedListener(new TextWatcher() {
            public void afterTextChanged(Editable s) {
                String q = s.toString().toUpperCase().trim();
                inCountryDisplay.setText(getCountryByTail(q));
                if (planeDatabase.containsKey(q)) {
                    CsvPlane data = planeDatabase.get(q);
                    inAirline.setText(data.airline);
                    inType.setText(data.type);
                    inMsn.setText(data.msn);
                }
            }
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
        });

        Button btnSave = createStyledButton("SPEICHERN & POSTEN");
        btnSave.setOnClickListener(v -> {
            if(!inTail.getText().toString().isEmpty()){
                String locRaw = inLocation.getText().toString();
                double[] coords = getCoordinatesForLocation(locRaw);

                myCollection.add(new PlaneEntry(
                        inTail.getText().toString().toUpperCase(),
                        inAirline.getText().toString(),
                        inType.getText().toString(),
                        inMsn.getText().toString(),
                        locRaw,
                        currentInDate.getText().toString(),
                        inCountryDisplay.getText().toString(),
                        selectedImageUri,
                        coords[0], coords[1]
                ));
                saveCollectionToStorage();

                uploadPostToServer(inTail.getText().toString(), inType.getText().toString(), locRaw, selectedImageUri);

                if(isMapLoaded) refreshMapPins();
                inTail.setText(""); inAirline.setText(""); inType.setText("");
                selectedImageUri = null;
                currentPreviewImage.setImageURI(null);
                Toast.makeText(this, "Gespeichert!", Toast.LENGTH_SHORT).show();
                viewPager.setCurrentItem(3, true);
            }
        });
        layout.addView(btnSave);
        layout.addView(new View(this){{setLayoutParams(new LinearLayout.LayoutParams(-1,300));}});
        scroll.addView(layout);
        return scroll;
    }

    private View createCommunityScreen() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(60, 20, 60, 40);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        TextView title = new TextView(this);
        title.setText("COMMUNITY FEED");
        title.setTextSize(10);
        title.setTextColor(parseColor("#64748B"));
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(10, 60, 0, 30);
        Button btnRefresh = new Button(this);
        btnRefresh.setText("↻");
        btnRefresh.setBackgroundColor(Color.TRANSPARENT);
        btnRefresh.setTextColor(parseColor(colorAccent));
        btnRefresh.setOnClickListener(v -> refreshCommunityFeed());
        head.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        head.addView(btnRefresh);
        layout.addView(head);

        communityFeedContainer = new LinearLayout(this);
        communityFeedContainer.setOrientation(LinearLayout.VERTICAL);
        communityFeedContainer.setPadding(0, 0, 0, 250);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(communityFeedContainer);
        layout.addView(scroll);
        refreshCommunityFeed();
        return layout;
    }

    private void loadSettings() {
        SharedPreferences prefs = getSharedPreferences("skylog_prefs", MODE_PRIVATE);
        isDarkMode = prefs.getBoolean("pref_dark_mode", true);
        colorPrimary = prefs.getString("pref_primary_color", "#0F172A");
        colorAccent = prefs.getString("pref_accent_color", "#0099FF");
        pilotName = prefs.getString("pref_pilot_name", "Captain");
        mapStyleIndex = prefs.getInt("pref_map_style", 0);
        serverIp = prefs.getString("pref_server_ip", "192.168.178.93");
    }

    private void saveSettings() {
        SharedPreferences prefs = getSharedPreferences("skylog_prefs", MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        editor.putBoolean("pref_dark_mode", isDarkMode);
        editor.putString("pref_primary_color", colorPrimary);
        editor.putString("pref_accent_color", colorAccent);
        editor.putString("pref_pilot_name", pilotName);
        editor.putInt("pref_map_style", mapStyleIndex);
        editor.putString("pref_server_ip", serverIp);
        editor.apply();
    }

    private void initAirportCoordinates() {
        airportCoordinates.put("EDDH", new double[]{53.6304, 9.9882});
        airportCoordinates.put("EDBH", new double[]{54.336324, 12.715248});
        airportCoordinates.put("EDHL", new double[]{53.805512, 10.703901});
        airportCoordinates.put("EDDB", new double[]{52.364931, 13.501044});
        airportCoordinates.put("EDDF", new double[]{50.0379, 8.5622});
        airportCoordinates.put("EDDM", new double[]{48.3537, 11.7750});
        airportCoordinates.put("EGLL", new double[]{51.4700, -0.4543});
        airportCoordinates.put("KJFK", new double[]{40.6413, -73.7781});
    }

    private void refreshUI() {
        int bgColor = isDarkMode ? parseColor("#020617") : parseColor("#F8FAFC");
        mainRootLayout.setBackgroundColor(bgColor);
        rootContainer.setBackgroundColor(bgColor);
        int headerStart = isDarkMode ? parseColor(colorPrimary) : parseColor("#FFFFFF");
        GradientDrawable headerBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{headerStart, headerStart, Color.TRANSPARENT});
        headerView.setBackground(headerBg);
        headerTitle.setTextColor(isDarkMode ? Color.WHITE : parseColor("#1E293B"));
        if(bottomNav != null) bottomNav.setBackgroundColor(isDarkMode ? parseColor("#0F172A") : Color.WHITE);
        headerView.removeAllViews();
        createHeaderContents();
        if(viewPager.getAdapter() != null) viewPager.getAdapter().notifyDataSetChanged();
        updateNavUI(viewPager.getCurrentItem());
        if(galleryContentContainer != null) updateGalleryView();
    }

    private void createHeader() {
        headerView = new FrameLayout(this);
        headerView.setLayoutParams(new LinearLayout.LayoutParams(-1, 350));
        headerView.setPadding(70, getStatusBarHeight() + 40, 70, 20);
        createHeaderContents();
        mainRootLayout.addView(headerView);
    }

    private void createHeaderContents() {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        headerTitle = new TextView(this);
        headerTitle.setText("SKYLOG");
        headerTitle.setTextSize(26);
        headerTitle.setTextColor(isDarkMode ? Color.WHITE : parseColor("#1E293B"));
        headerTitle.setTypeface(Typeface.create("sans-serif-black", Typeface.NORMAL));
        headerTitle.setLetterSpacing(0.2f);
        headerSubtitle = new TextView(this);
        headerSubtitle.setText(NAV_ITEMS[viewPager != null ? viewPager.getCurrentItem() : 1]);
        headerSubtitle.setTextSize(11);
        headerSubtitle.setTextColor(parseColor("#94A3B8"));
        headerSubtitle.setLetterSpacing(0.4f);
        TextView pilotBadge = new TextView(this);
        pilotBadge.setText("PILOT: " + pilotName.toUpperCase());
        pilotBadge.setTextSize(9);
        pilotBadge.setTextColor(parseColor(colorAccent));
        container.addView(headerTitle);
        container.addView(headerSubtitle);
        container.addView(pilotBadge);
        headerView.addView(container);
    }

    private void animateHeaderSubtitle(String newText) {
        headerSubtitle.animate().alpha(0f).setDuration(150).withEndAction(() -> {
            headerSubtitle.setText(newText);
            headerSubtitle.animate().alpha(1f).setDuration(150).start();
        }).start();
    }

    private void hideKeyboard() {
        View view = this.getCurrentFocus();
        if (view != null) {
            android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) getSystemService(Activity.INPUT_METHOD_SERVICE);
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }

    private void startPremiumIntroAnimation() {
        FrameLayout splash = new FrameLayout(this);
        splash.setBackgroundColor(parseColor("#020617"));
        splash.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        splash.setElevation(100f);
        splash.setClickable(true);

        TextView title = new TextView(this);
        title.setText("SKYLOG");
        title.setTextSize(40);
        title.setTextColor(Color.WHITE);
        title.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        title.setGravity(Gravity.CENTER);
        title.setAlpha(0f);
        splash.addView(title, new FrameLayout.LayoutParams(-1,-1));

        TextView plane = new TextView(this);
        plane.setText("✈️");
        plane.setTextSize(50);
        // Startposition: Unten links
        plane.setTranslationY(800f);
        plane.setTranslationX(-500f);
        splash.addView(plane, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        rootContainer.addView(splash);

        // 1. Titel erscheint
        title.animate().alpha(1f).setDuration(800).start();

        // 2. Flugzeug startet durch (Takeoff Animation)
        ObjectAnimator pX = ObjectAnimator.ofFloat(plane, "translationX", -500f, 600f);
        ObjectAnimator pY = ObjectAnimator.ofFloat(plane, "translationY", 800f, -800f);
        ObjectAnimator pR = ObjectAnimator.ofFloat(plane, "rotation", 0f, -45f); // Nase hochziehen

        AnimatorSet flight = new AnimatorSet();
        flight.playTogether(pX, pY, pR);
        flight.setDuration(1800);
        flight.setStartDelay(300);
        flight.setInterpolator(new AccelerateDecelerateInterpolator());

        // 3. Titel pulsiert kurz wenn Flugzeug "vorbeifliegt"
        ObjectAnimator tS1 = ObjectAnimator.ofFloat(title, "scaleX", 1f, 1.2f);
        ObjectAnimator tS2 = ObjectAnimator.ofFloat(title, "scaleY", 1f, 1.2f);
        AnimatorSet pulse = new AnimatorSet();
        pulse.playTogether(tS1, tS2);
        pulse.setDuration(400);
        pulse.setStartDelay(1000);
        pulse.setInterpolator(new OvershootInterpolator());

        flight.start();
        pulse.start();

        // 4. Alles ausblenden
        flight.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                splash.animate()
                        .alpha(0f)
                        .scaleX(1.1f)
                        .scaleY(1.1f)
                        .setDuration(600)
                        .withEndAction(() -> rootContainer.removeView(splash))
                        .start();
            }
        });
    }

    private View createMapScreen() {
        FrameLayout layout = new FrameLayout(this);
        mapView = new WebView(this);
        mapView.getSettings().setJavaScriptEnabled(true);
        mapView.setWebViewClient(new WebViewClient(){
            @Override public void onPageFinished(WebView view, String url) { isMapLoaded=true; refreshMapPins(); }
        });
        mapView.loadDataWithBaseURL(null, "<!DOCTYPE html><html><head><meta name='viewport' content='width=device-width, initial-scale=1.0'><link rel='stylesheet' href='https://unpkg.com/leaflet@1.9.4/dist/leaflet.css'/><script src='https://unpkg.com/leaflet@1.9.4/dist/leaflet.js'></script><style>body{margin:0;padding:0;}#map{height:100vh;}</style></head><body><div id='map'></div><script>var map=L.map('map',{zoomControl:false}).setView([51.1657,10.4515],4);L.tileLayer('https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png',{maxZoom:19}).addTo(map);var markers=L.layerGroup().addTo(map);function addMarker(lat,lng,t){L.marker([lat,lng]).bindPopup(t).addTo(markers);}function clearMarkers(){markers.clearLayers();}</script></body></html>", "text/html", "UTF-8", null);
        layout.addView(mapView, new FrameLayout.LayoutParams(-1,-1));
        return layout;
    }

    private void refreshMapPins() {
        if (!isMapLoaded || mapView == null) return;
        mapView.evaluateJavascript("clearMarkers();", null);
        for (PlaneEntry e : myCollection) {
            if (e.lat != 0.0) mapView.evaluateJavascript("addMarker(" + e.lat + ", " + e.lon + ", '" + e.tail + "');", null);
        }
    }

    private View createSearchScreen() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(60, 20, 60, 40);
        layout.addView(createSectionHeader("DATENBANK DURCHSUCHEN"));
        EditText search = createStyledInput(layout, "KENNZEICHEN", "Suche...");
        ScrollView scroll = new ScrollView(this);
        LinearLayout res = new LinearLayout(this);
        res.setOrientation(LinearLayout.VERTICAL);
        search.addTextChangedListener(new TextWatcher() {
            public void afterTextChanged(Editable s) {
                res.removeAllViews();
                String q = s.toString().toUpperCase();
                if(q.length()<2) return;
                int count=0;
                for(Map.Entry<String,CsvPlane> e : planeDatabase.entrySet()){
                    if(e.getKey().contains(q)){
                        res.addView(createElegantCard(new PlaneEntry(e.getKey(),e.getValue().airline,e.getValue().type,e.getValue().msn,"","","",null,0,0)));
                        if(++count>20) break;
                    }
                }
            }
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
        });
        scroll.addView(res);
        layout.addView(scroll);
        return layout;
    }

    private View createGalleryScreen() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(60, 20, 60, 40);
        galleryContentContainer = new LinearLayout(this);
        galleryContentContainer.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(galleryContentContainer);
        layout.addView(scroll);
        updateGalleryView();
        return layout;
    }

    private void updateGalleryView() {
        galleryContentContainer.removeAllViews();
        if (currentAlbumTail == null) {
            galleryContentContainer.addView(createSectionHeader("MEINE SAMMLUNG"));
            Map<String, List<PlaneEntry>> albums = new HashMap<>();
            for (PlaneEntry e : myCollection) {
                if (!albums.containsKey(e.tail)) albums.put(e.tail, new ArrayList<>());
                albums.get(e.tail).add(e);
            }
            if(albums.isEmpty()) { TextView tv=new TextView(this); tv.setText("Noch keine Einträge."); galleryContentContainer.addView(tv); return; }
            for (String tail : albums.keySet()) galleryContentContainer.addView(createAlbumCard(tail, albums.get(tail).size(), albums.get(tail).get(0)));
        } else {
            TextView back = new TextView(this);
            back.setText("< ZURÜCK");
            back.setTextColor(parseColor(colorAccent));
            back.setOnClickListener(v -> { currentAlbumTail=null; updateGalleryView(); });
            galleryContentContainer.addView(back);
            galleryContentContainer.addView(createSectionHeader("LOG: " + currentAlbumTail));
            for(PlaneEntry e : myCollection) if(e.tail.equals(currentAlbumTail)) galleryContentContainer.addView(createDetailEntryCard(e));
        }
    }

    private View createDetailEntryCard(PlaneEntry e) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(40,40,40,40);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(30);
        bg.setColor(parseColor(isDarkMode?"#1E293B":"#FFFFFF"));
        c.setBackground(bg);

        if(e.imageUri != null) {
            ImageView img = new ImageView(this);
            loadOptimizedImage(e.imageUri, img, 500, 500);
            img.setClipToOutline(true);
            img.setOnClickListener(v->showImageFullScreen(e.imageUri));
            c.addView(img, new LinearLayout.LayoutParams(-1, 500));
        }

        TextView t1 = new TextView(this); t1.setText(e.tail); t1.setTextColor(parseColor(colorAccent)); t1.setTextSize(18); c.addView(t1);
        TextView t2 = new TextView(this); t2.setText(e.airline); t2.setTextColor(Color.GRAY); c.addView(t2);

        TextView t3 = new TextView(this);
        t3.setText("Typ: " + e.type + " | MSN: " + e.msn);
        t3.setTextColor(Color.LTGRAY);
        c.addView(t3);

        TextView t4 = new TextView(this);
        t4.setText("Datum: " + e.date + " | Ort: " + e.location);
        t4.setTextColor(Color.LTGRAY);
        t4.setTextSize(10);
        c.addView(t4);

        Button del = new Button(this); del.setText("Löschen"); del.setTextColor(Color.RED);
        del.setOnClickListener(v->{
            // 1. Lokal löschen
            myCollection.remove(e);
            saveCollectionToStorage();
            updateGalleryView();

            // 2. Vom Server löschen
            deletePostFromServer(e.tail);
        });
        c.addView(del);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1,-2); lp.setMargins(0,0,0,30); c.setLayoutParams(lp);
        return c;
    }

    private View createAlbumCard(String tail, int count, PlaneEntry cover) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(40,40,40,40);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(30);
        bg.setColor(parseColor(isDarkMode?"#1E293B":"#FFFFFF"));
        c.setBackground(bg);
        c.setOnClickListener(v->{ currentAlbumTail=tail; updateGalleryView(); });
        TextView t1 = new TextView(this); t1.setText(tail); t1.setTextColor(parseColor(colorAccent)); t1.setTextSize(20); c.addView(t1);
        TextView t2 = new TextView(this); t2.setText(count + " Einträge"); t2.setTextColor(Color.GRAY); c.addView(t2);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1,-2); lp.setMargins(0,0,0,30); c.setLayoutParams(lp);
        return c;
    }

    private View createElegantCard(PlaneEntry e) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(40,30,40,30);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(30);
        bg.setColor(parseColor(isDarkMode?"#1E293B":"#FFFFFF"));
        c.setBackground(bg);
        TextView t1 = new TextView(this); t1.setText(e.tail); t1.setTextColor(parseColor(colorAccent)); c.addView(t1);
        TextView t2 = new TextView(this); t2.setText(e.airline); t2.setTextColor(Color.GRAY); c.addView(t2);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1,-2); lp.setMargins(0,0,0,20); c.setLayoutParams(lp);
        return c;
    }

    private View createSettingsScreen() {
        ScrollView sv = new ScrollView(this);
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setPadding(60,20,60,60);

        l.addView(createSectionHeader("SERVER ADRESSE"));
        // Hint angepasst
        EditText ip = createStyledInput(l,"IP ODER NGROK URL","192.168... oder https://..."); ip.setText(serverIp);
        ip.addTextChangedListener(new TextWatcher() {
            public void afterTextChanged(Editable s) { serverIp=s.toString(); saveSettings(); }
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
        });

        Button testBtn = createStyledButton("VERBINDUNG TESTEN");
        testBtn.setOnClickListener(v -> testServerConnection());
        l.addView(testBtn);

        l.addView(createSectionHeader("USER"));
        EditText user = createStyledInput(l,"NAME","..."); user.setText(pilotName);
        user.addTextChangedListener(new TextWatcher() {
            public void afterTextChanged(Editable s) { pilotName=s.toString(); saveSettings(); }
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
        });
        sv.addView(l);
        return sv;
    }

    private EditText createStyledInput(LinearLayout p, String l, String h) {
        TextView tv=new TextView(this); tv.setText(l); tv.setTextColor(parseColor(colorAccent)); tv.setTextSize(10); p.addView(tv);
        EditText et=new EditText(this); et.setHint(h); et.setTextColor(isDarkMode?Color.WHITE:Color.BLACK);
        GradientDrawable bg=new GradientDrawable(); bg.setColor(parseColor(isDarkMode?"#1E293B":"#F1F5F9")); bg.setCornerRadius(15);
        et.setBackground(bg); et.setPadding(20,20,20,20); p.addView(et);
        return et;
    }

    private Button createStyledButton(String t) {
        Button b=new Button(this); b.setText(t); b.setTextColor(Color.WHITE);
        GradientDrawable bg=new GradientDrawable(); bg.setColor(parseColor(colorAccent)); bg.setCornerRadius(100);
        b.setBackground(bg); LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.setMargins(0,50,0,0); b.setLayoutParams(lp);
        return b;
    }

    private TextView createSectionHeader(String t) {
        TextView tv=new TextView(this); tv.setText(t); tv.setTextColor(Color.GRAY); tv.setTextSize(10); tv.setPadding(0,40,0,10); return tv;
    }

    private void loadOptimizedImage(Uri uri, ImageView target, int reqWidth, int reqHeight) {
        if (uri == null) return;
        imageExecutor.execute(() -> {
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception e) {}

            try {
                InputStream is = getContentResolver().openInputStream(uri);
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeStream(is, null, options);
                is.close();
                options.inSampleSize = 2;
                options.inJustDecodeBounds = false;
                is = getContentResolver().openInputStream(uri);
                Bitmap bitmap = BitmapFactory.decodeStream(is, null, options);
                is.close();
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (bitmap != null) { target.setImageBitmap(bitmap); target.setScaleType(ImageView.ScaleType.CENTER_CROP); }
                });
            } catch (Exception e) { e.printStackTrace(); }
        });
    }

    private void showImageFullScreen(Uri u) {
        Dialog d = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        ImageView iv = new ImageView(this); iv.setImageURI(u); iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        d.setContentView(iv); d.show();
    }

    private int getStatusBarHeight() {
        int result = 0;
        int resourceId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (resourceId > 0) result = getResources().getDimensionPixelSize(resourceId);
        return result;
    }

    private String getCountryByTail(String tail) {
        if(tail==null) return "";
        if(tail.startsWith("D-")) return "Germany";
        if(tail.startsWith("N")) return "USA";
        return "Unknown";
    }

    private double[] getCoordinatesForLocation(String l) {
        if(l==null) return new double[]{0,0};
        return airportCoordinates.getOrDefault(l.toUpperCase(), new double[]{0,0});
    }

    private void saveCollectionToStorage() {
        SharedPreferences.Editor editor = getSharedPreferences("skylog_prefs", MODE_PRIVATE).edit();
        JSONArray arr = new JSONArray();
        for(PlaneEntry e : myCollection) {
            try {
                JSONObject o = new JSONObject();
                o.put("t", e.tail);
                o.put("a", e.airline);
                o.put("ty", e.type);
                o.put("m", e.msn);
                o.put("d", e.date);
                o.put("u", e.imageUri);
                o.put("lat", e.lat);
                o.put("lon", e.lon);
                arr.put(o);
            } catch(Exception ex){}
        }
        editor.putString("my_planes", arr.toString());
        editor.apply();
    }

    private void loadCollectionFromStorage() {
        String json = getSharedPreferences("skylog_prefs", MODE_PRIVATE).getString("my_planes", null);
        if(json!=null) {
            try {
                JSONArray arr = new JSONArray(json);
                myCollection.clear();
                for(int i=0;i<arr.length();i++){
                    JSONObject o=arr.getJSONObject(i);
                    Uri u = o.has("u") && !o.getString("u").isEmpty() ? Uri.parse(o.getString("u")) : null;
                    String type = o.has("ty") ? o.getString("ty") : "Unknown Type";
                    String msn = o.has("m") ? o.getString("m") : "";
                    String date = o.has("d") ? o.getString("d") : "";
                    myCollection.add(new PlaneEntry(o.getString("t"), o.optString("a"), type, msn, "", date, "", u, o.optDouble("lat"), o.optDouble("lon")));
                }
            } catch(Exception e){}
        }
    }

    private void loadJsonData() {
        try {
            InputStream is = getAssets().open("planes.json");
            byte[] b = new byte[is.available()]; is.read(b); is.close();
            JSONArray arr = new JSONArray(new String(b, StandardCharsets.UTF_8));
            for(int i=0; i<arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                planeDatabase.put(o.optString("n"), new CsvPlane(o.optString("a"), o.optString("t"), o.optString("m")));
            }
        } catch(Exception e){}
    }

    private static class CsvPlane { String airline, type, msn; CsvPlane(String a,String t,String m){airline=a;type=t;msn=m;} }
    private static class SocialEntry {
        int id;
        String userName, aircraft, tail, location, imageBase64;
        int likes;
        SocialEntry(int id, String u, String a, String t, int l, String loc, String img) {
            this.id=id; userName=u; aircraft=a; tail=t; likes=l; location=loc; imageBase64=img;
        }
    }
    private static class PlaneEntry {
        String tail, airline, type, msn, location, date, country; Uri imageUri; double lat, lon;
        PlaneEntry(String t,String a,String ty,String m,String l,String d,String c,Uri u,double la,double lo){
            tail=t;airline=a;type=ty;msn=m;location=l;date=d;country=c;imageUri=u;lat=la;lon=lo;
        }
    }
}

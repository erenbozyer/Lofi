package com.example.lofi;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.example.lofi.engine.FilmLibrary;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Film seçici ekranı.
 *
 * <p>515 film tarifini aranabilir ve filtrelenebilir tek bir listede gösterir.
 * Arama film adında anlık ve büyük/küçük harf duyarsız çalışır. Filtreler
 * ailelere ayrılmıştır: marka, kaynak, ton ve efekt. Aynı aile içindeki
 * seçimler OR, farklı aileler arasındaki seçimler AND olarak değerlendirilir;
 * yani her aktif aile ayrı bir kısıtlamadır. Seçilen film, çağıran ekrana
 * {@link #EXTRA_SELECTED_NAME} ile döndürülür.</p>
 */
public class FilmPickerActivity extends Activity {

    private static final String TAG = "LofiFilmPicker";

    /** MainActivity'nin onActivityResult ile okuduğu seçim anahtarları. */
    public static final String EXTRA_SELECTED_NAME = "selected_film_name";
    public static final String EXTRA_SELECTED_SOURCE = "selected_film_source";
    /** Açılışta mevcut seçimi işaretlemek için kullanılan isteğe bağlı ipuçları. */
    public static final String EXTRA_CURRENT_NAME = "current_film_name";
    public static final String EXTRA_CURRENT_SOURCE = "current_film_source";

    private static final String SOURCE_XMP = "XMP";
    private static final String SOURCE_CUBE = "CUBE";
    private static final String SOURCE_USER = "USER";
    private static final String TONE_COLOR = "color";
    private static final String TONE_MONO = "mono";
    private static final String EFFECT_FILM = "film";
    private static final String EFFECT_CINEMATIC = "cinematic";

    /** Arama yazımında filtrelemeyi bu kadar bekletir (debounce). */
    private static final long SEARCH_DEBOUNCE_MS = 150L;

    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    /**
     * Film adlarında tekrar eden marka kelimeleri. Etiket ile eşleşme
     * anahtarı bilinçli olarak ayrı tutulur: örneğin "Lomography" etiketi
     * LomoChrome kayıtlarını da kapsar, "Panasonic" kayıtları ise "Pana ..."
     * adıyla geçer. Yalnızca katalogda en az bir eşleşme olan markalar
     * çip olarak gösterilir.
     */
    private static final Brand[] BRAND_CANDIDATES = {
            new Brand("Kodak", "kodak"),
            new Brand("Kodachrome", "kodachrome"),
            new Brand("Lomography", "lomo"),
            new Brand("Fuji", "fuji"),
            new Brand("Ilford", "ilford"),
            new Brand("Polaroid", "polaroid"),
            new Brand("Agfa", "agfa"),
            new Brand("Leica", "leica"),
            new Brand("Hasselblad", "hasselblad"),
            new Brand("Ricoh", "ricoh"),
            new Brand("Cinestill", "cinestill"),
            new Brand("Panasonic", "pana"),
            new Brand("Fomapan", "fomapan"),
            new Brand("Rollei", "rollei"),
            new Brand("Adox", "adox")
    };

    private final List<Item> items = new ArrayList<>();
    private final List<Item> visible = new ArrayList<>();
    private final Set<String> brandKeys = new LinkedHashSet<>();
    private final Set<String> sourceKeys = new LinkedHashSet<>();
    private final Set<String> toneKeys = new LinkedHashSet<>();
    private final Set<String> effectKeys = new LinkedHashSet<>();
    private final List<ChipView> brandChips = new ArrayList<>();
    private final List<ChipView> sourceChips = new ArrayList<>();
    private final List<ChipView> toneChips = new ArrayList<>();
    private final List<ChipView> effectChips = new ArrayList<>();

    private EditText search;
    private TextView title;
    private TextView result;
    private TextView reset;
    private TextView empty;
    private ListView list;
    private LinearLayout brandRow;
    private LinearLayout metaRow;
    private FilmAdapter adapter;

    private String query = "";
    private String queryLower = "";

    private final Handler searchHandler = new Handler(Looper.getMainLooper());
    private final Runnable searchDebounce = () -> {
        CharSequence text = search != null ? search.getText() : null;
        query = text == null ? "" : text.toString().trim();
        queryLower = query.toLowerCase(Locale.ROOT);
        applyFilters(true);
    };
    private String currentName;
    private String currentSource;
    private boolean loading = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window window = getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(c(R.color.lofi_bg));
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        window.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);

        setContentView(R.layout.activity_film_picker);

        currentName = getIntent().getStringExtra(EXTRA_CURRENT_NAME);
        currentSource = getIntent().getStringExtra(EXTRA_CURRENT_SOURCE);

        title = findViewById(R.id.film_picker_title);
        result = findViewById(R.id.film_picker_result);
        reset = findViewById(R.id.film_picker_reset);
        empty = findViewById(R.id.film_picker_empty);
        list = findViewById(R.id.film_picker_list);
        search = findViewById(R.id.film_picker_search);
        brandRow = findViewById(R.id.film_picker_brand_row);
        metaRow = findViewById(R.id.film_picker_meta_row);

        View header = findViewById(R.id.film_picker_header);
        LinearLayout.LayoutParams headerLp =
                (LinearLayout.LayoutParams) header.getLayoutParams();
        headerLp.topMargin = statusBarHeight() + dp(14);
        headerLp.leftMargin = dp(18);
        headerLp.rightMargin = dp(18);
        header.setLayoutParams(headerLp);

        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);

        setupList();
        setupSearch();
        setupReset();
        setLoadingState();

        findViewById(R.id.film_picker_close).setOnClickListener(v -> finish());

        loadCatalog();
    }

    @Override
    protected void onDestroy() {
        searchHandler.removeCallbacks(searchDebounce);
        super.onDestroy();
    }

    // ------------------------------------------------------------------
    // Katalog
    // ------------------------------------------------------------------

    private void loadCatalog() {
        new Thread(() -> {
            try {
                final FilmLibrary lib = FilmLibrary.getShared(getApplicationContext());
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    onCatalogLoaded(lib);
                });
            } catch (final Exception e) {
                Log.e(TAG, "Film kataloğu yüklenemedi", e);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    onCatalogError();
                });
            }
        }, "film-picker").start();
    }

    private void onCatalogLoaded(FilmLibrary lib) {
        items.clear();
        for (FilmLibrary.Entry entry : lib.entries()) items.add(new Item(entry));
        loading = false;
        title.setText(getString(R.string.film_picker_title, items.size()));
        buildBrandChips();
        buildMetaChips();
        applyFilters(true);
    }

    private void onCatalogError() {
        loading = false;
        title.setText(R.string.film_picker_heading);
        result.setText(R.string.film_picker_load_error);
        empty.setText(R.string.film_picker_load_error);
        empty.setVisibility(View.VISIBLE);
        list.setVisibility(View.GONE);
        reset.setVisibility(View.GONE);
    }

    private void setLoadingState() {
        title.setText(R.string.film_picker_heading);
        result.setText(R.string.film_loading);
        empty.setText(R.string.film_loading);
        empty.setVisibility(View.VISIBLE);
        list.setVisibility(View.GONE);
        reset.setVisibility(View.GONE);
    }

    // ------------------------------------------------------------------
    // Arayüz kurulumu
    // ------------------------------------------------------------------

    private void setupList() {
        adapter = new FilmAdapter();
        list.setAdapter(adapter);
        list.setBackgroundColor(c(R.color.lofi_surface));
        list.setDivider(new ColorDrawable(c(R.color.lofi_outline)));
        list.setDividerHeight(dp(1));
        // Film seçici satırı için belgelenmiş amber %20 seçim rengi.
        list.setSelector(new ColorDrawable(0x33E8642A));
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setFastScrollEnabled(true);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < visible.size()) select(visible.get(position));
        });
    }

    private void setupSearch() {
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override
            public void afterTextChanged(Editable s) {
                searchHandler.removeCallbacks(searchDebounce);
                searchHandler.postDelayed(searchDebounce, SEARCH_DEBOUNCE_MS);
            }
        });
        search.setOnEditorActionListener((v, actionId, event) -> {
            InputMethodManager imm =
                    (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
            return true;
        });
    }

    private void setupReset() {
        reset.setOnClickListener(v -> clearFilters());
    }

    // ------------------------------------------------------------------
    // Filtre çipleri
    // ------------------------------------------------------------------

    private void buildBrandChips() {
        brandRow.removeAllViews();
        brandChips.clear();
        for (Brand brand : BRAND_CANDIDATES) {
            boolean present = false;
            for (Item item : items) {
                if (item.lowerName.contains(brand.token)) {
                    present = true;
                    break;
                }
            }
            if (present) addChip(brandRow, brandChips, brandKeys, brand.token, brand.label);
        }
    }

    private void buildMetaChips() {
        metaRow.removeAllViews();
        sourceChips.clear();
        toneChips.clear();
        effectChips.clear();

        addGroupLabel(metaRow, R.string.film_picker_group_source);
        addChip(metaRow, sourceChips, sourceKeys, SOURCE_XMP,
                getString(R.string.film_picker_source_xmp));
        addChip(metaRow, sourceChips, sourceKeys, SOURCE_CUBE,
                getString(R.string.film_picker_source_cube));
        addChip(metaRow, sourceChips, sourceKeys, SOURCE_USER,
                getString(R.string.film_picker_source_user));

        addDivider(metaRow);

        addGroupLabel(metaRow, R.string.film_picker_group_tone);
        addChip(metaRow, toneChips, toneKeys, TONE_COLOR,
                getString(R.string.film_picker_tone_color));
        addChip(metaRow, toneChips, toneKeys, TONE_MONO,
                getString(R.string.film_picker_tone_mono));

        addDivider(metaRow);

        addGroupLabel(metaRow, R.string.film_picker_group_effect);
        addChip(metaRow, effectChips, effectKeys, EFFECT_FILM,
                getString(R.string.film_picker_effect_film));
        addChip(metaRow, effectChips, effectKeys, EFFECT_CINEMATIC,
                getString(R.string.film_picker_effect_cinematic));
    }

    private void addChip(LinearLayout row, List<ChipView> chips, final Set<String> target,
                         final String key, String label) {
        TextView chip = text("", 11, c(R.color.lofi_cream), medium());
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setBackgroundResource(R.drawable.filmpicker_chip);
        chip.setPadding(dp(12), 0, dp(12), 0);
        chip.setMinHeight(dp(32));
        chip.setLetterSpacing(0.04f);
        chip.setClickable(true);
        chip.setFocusable(true);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WC, dp(32));
        lp.rightMargin = dp(8);
        row.addView(chip, lp);

        ChipView chipView = new ChipView(key, label, chip);
        chips.add(chipView);
        chip.setOnClickListener(v -> {
            if (!target.remove(key)) target.add(key);
            applyFilters(true);
        });
    }

    private void addGroupLabel(LinearLayout row, int resId) {
        TextView label = text(getString(resId), 10, c(R.color.lofi_amber), medium());
        label.setLetterSpacing(0.18f);
        label.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WC, dp(32));
        lp.rightMargin = dp(8);
        row.addView(label, lp);
    }

    private void addDivider(LinearLayout row) {
        View divider = new View(this);
        divider.setBackgroundColor(c(R.color.lofi_outline));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(1), dp(20));
        lp.leftMargin = dp(8);
        lp.rightMargin = dp(8);
        row.addView(divider, lp);
    }

    private void updateChipCounts(int[] brandCounts, int[] sourceCounts,
                                  int[] toneCounts, int[] effectCounts) {
        for (int i = 0; i < brandChips.size(); i++) {
            ChipView chip = brandChips.get(i);
            updateChip(chip, brandCounts[i], brandKeys.contains(chip.key));
        }
        for (int i = 0; i < sourceChips.size(); i++) {
            ChipView chip = sourceChips.get(i);
            updateChip(chip, sourceCounts[i], sourceKeys.contains(chip.key));
        }
        for (int i = 0; i < toneChips.size(); i++) {
            ChipView chip = toneChips.get(i);
            updateChip(chip, toneCounts[i], toneKeys.contains(chip.key));
        }
        for (int i = 0; i < effectChips.size(); i++) {
            ChipView chip = effectChips.get(i);
            updateChip(chip, effectCounts[i], effectKeys.contains(chip.key));
        }
    }

    private void updateChip(ChipView chip, int count, boolean selected) {
        chip.view.setText(getString(R.string.film_picker_chip, chip.label, count));
        chip.view.setSelected(selected);
        chip.view.setTextColor(c(selected ? R.color.lofi_amber : R.color.lofi_cream));
        chip.view.setAlpha(selected || count > 0 ? 1f : 0.45f);
    }

    // ------------------------------------------------------------------
    // Sayaçlar ve filtreleme
    // ------------------------------------------------------------------

    private void applyFilters(boolean resetScroll) {
        if (loading) return;

        // Tek geçiş: her kayıt için dört aile kararı bir kez hesaplanır; liste ve
        // çip sayaçları (her sayaç kendi ailesini yok sayar) aynı geçişte doldurulur.
        int selectedBrandMask = 0;
        for (int i = 0; i < BRAND_CANDIDATES.length; i++) {
            if (brandKeys.contains(BRAND_CANDIDATES[i].token)) selectedBrandMask |= 1 << i;
        }
        int[] brandChipBits = new int[brandChips.size()];
        for (int i = 0; i < brandChips.size(); i++) {
            String token = brandChips.get(i).key;
            for (int c = 0; c < BRAND_CANDIDATES.length; c++) {
                if (BRAND_CANDIDATES[c].token.equals(token)) {
                    brandChipBits[i] = 1 << c;
                    break;
                }
            }
        }
        int[] brandCounts = new int[brandChips.size()];
        int[] sourceCounts = new int[sourceChips.size()];
        int[] toneCounts = new int[toneChips.size()];
        int[] effectCounts = new int[effectChips.size()];

        boolean brandActive = !brandKeys.isEmpty();
        boolean sourceActive = !sourceKeys.isEmpty();
        boolean toneActive = !toneKeys.isEmpty();
        boolean effectActive = !effectKeys.isEmpty();

        visible.clear();
        for (Item item : items) {
            if (!queryLower.isEmpty() && !item.lowerName.contains(queryLower)) continue;

            boolean brandOk = !brandActive
                    || (item.brandMask & selectedBrandMask) != 0;
            boolean sourceOk = !sourceActive || sourceKeys.contains(item.sourceKey);
            boolean toneOk = !toneActive
                    || toneKeys.contains(item.mono ? TONE_MONO : TONE_COLOR);
            boolean effectOk = !effectActive || matchesEffect(item);

            if (brandOk && sourceOk && toneOk && effectOk) visible.add(item);

            if (sourceOk && toneOk && effectOk) {
                for (int i = 0; i < brandChips.size(); i++) {
                    if ((item.brandMask & brandChipBits[i]) != 0) brandCounts[i]++;
                }
            }
            if (brandOk && toneOk && effectOk) {
                for (int i = 0; i < sourceChips.size(); i++) {
                    if (sourceChips.get(i).key.equals(item.sourceKey)) sourceCounts[i]++;
                }
            }
            if (brandOk && sourceOk && effectOk) {
                String toneKey = item.mono ? TONE_MONO : TONE_COLOR;
                for (int i = 0; i < toneChips.size(); i++) {
                    if (toneChips.get(i).key.equals(toneKey)) toneCounts[i]++;
                }
            }
            if (brandOk && sourceOk && toneOk) {
                for (int i = 0; i < effectChips.size(); i++) {
                    ChipView chip = effectChips.get(i);
                    boolean match = EFFECT_CINEMATIC.equals(chip.key)
                            ? item.cinematic : item.filmStyle;
                    if (match) effectCounts[i]++;
                }
            }
        }
        adapter.notifyDataSetChanged();

        boolean none = visible.isEmpty();
        empty.setVisibility(none ? View.VISIBLE : View.GONE);
        list.setVisibility(none ? View.GONE : View.VISIBLE);
        if (none) empty.setText(R.string.film_picker_empty);
        if (resetScroll && !none) list.setSelection(0);

        result.setText(getString(R.string.film_picker_results, visible.size(), items.size()));
        reset.setVisibility(hasActiveFilters() ? View.VISIBLE : View.GONE);
        updateChipCounts(brandCounts, sourceCounts, toneCounts, effectCounts);
    }

    private void clearFilters() {
        brandKeys.clear();
        sourceKeys.clear();
        toneKeys.clear();
        effectKeys.clear();
        searchHandler.removeCallbacks(searchDebounce);
        query = "";
        queryLower = "";
        if (search.getText().length() > 0) {
            search.setText(""); // izleyici debounce zamanlar; aşağıda iptal edilir
            searchHandler.removeCallbacks(searchDebounce);
        }
        applyFilters(true);
    }

    private boolean hasActiveFilters() {
        return !query.isEmpty() || !brandKeys.isEmpty() || !sourceKeys.isEmpty()
                || !toneKeys.isEmpty() || !effectKeys.isEmpty();
    }

    private static final class Brand {
        final String label;
        final String token;

        Brand(String label, String token) {
            this.label = label;
            this.token = token;
        }
    }

    private static final class ChipView {
        final String key;
        final String label;
        final TextView view;

        ChipView(String key, String label, TextView view) {
            this.key = key;
            this.label = label;
            this.view = view;
        }
    }

    /**
     * Efekt ailesi kararı: aynı aile içinde OR (film veya sinematik).
     * Diğer aile kararları ve sayaç["kendi ailesini yok say"] mantığı
     * {@link #applyFilters(boolean)} içindeki tek geçişte hesaplanır.
     */
    private boolean matchesEffect(Item item) {
        for (String key : effectKeys) {
            if (EFFECT_FILM.equals(key) && item.filmStyle) return true;
            if (EFFECT_CINEMATIC.equals(key) && item.cinematic) return true;
        }
        return false;
    }

    private boolean isCurrent(Item item) {
        if (currentName == null) return false;
        if (!currentName.equals(item.entry.name)) return false;
        return currentSource == null
                || (item.entry.source != null
                    && currentSource.equalsIgnoreCase(item.entry.source));
    }

    private void select(Item item) {
        Intent data = new Intent();
        data.putExtra(EXTRA_SELECTED_NAME, item.entry.name);
        data.putExtra(EXTRA_SELECTED_SOURCE, item.entry.source);
        setResult(Activity.RESULT_OK, data);
        finish();
    }

    // ------------------------------------------------------------------
    // Veri modeli
    // ------------------------------------------------------------------

    private static final class Item {
        final FilmLibrary.Entry entry;
        final String displayName;
        final String lowerName;
        final String sourceKey;
        final boolean mono;
        final boolean cinematic;
        final boolean filmStyle;
        /** BRAND_CANDIDATES indeksleriyle eşlenen marka belirteç biti maskesi. */
        final int brandMask;

        Item(FilmLibrary.Entry entry) {
            this.entry = entry;
            this.displayName = displayName(entry.name);
            this.lowerName = this.displayName.toLowerCase(Locale.ROOT);
            int mask = 0;
            for (int i = 0; i < BRAND_CANDIDATES.length; i++) {
                if (this.lowerName.contains(BRAND_CANDIDATES[i].token)) mask |= 1 << i;
            }
            this.brandMask = mask;
            this.sourceKey = sourceKey(entry);
            this.mono = isMono(entry);
            this.cinematic = isCinematic(entry);
            this.filmStyle = !mono && !cinematic;
        }
    }

    private static String displayName(String raw) {
        if (raw == null) return "";
        return raw.replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'");
    }

    private static String sourceKey(FilmLibrary.Entry entry) {
        String source = entry.source == null
                ? "" : entry.source.trim().toLowerCase(Locale.ROOT);
        if ("xmp".equals(source)) return SOURCE_XMP;
        if ("cube".equals(source) || "lut".equals(source)) return SOURCE_CUBE;
        if ("user".equals(source)) return SOURCE_USER;
        return source.toUpperCase(Locale.ROOT);
    }

    /**
     * Siyah-beyaz ayrımı öncelikle Entry.stock.mono ile yapılır. 3D LUT
     * kayıtlarında stock NEUTRAL olduğu için mono bilgisi yalnızca adda
     * taşınır; "Bw Silver", "Leica Mono", "Pana L Monochrome" gibi LUT'lar
     * bu ad ipuçlarıyla siyah-beyaz sayılır.
     */
    private static boolean isMono(FilmLibrary.Entry entry) {
        if (entry.stock != null && entry.stock.mono) return true;
        if (!entry.isLut()) return false;
        String name = displayName(entry.name).toLowerCase(Locale.ROOT);
        return name.contains("mono") || name.contains("bw") || name.contains("b&w")
                || name.contains("black") || name.contains("white")
                || name.contains("noir");
    }

    /**
     * Sinematik efektler kategori veya ad üzerinden etiketlenir. "cine"
     * yerine daha dar kalıplar kullanılır; böylece "CineStill" markası
     * yanlışlıkla sinematik sayılmaz.
     */
    private static boolean isCinematic(FilmLibrary.Entry entry) {
        String name = displayName(entry.name).toLowerCase(Locale.ROOT);
        String category = entry.category == null
                ? "" : entry.category.toLowerCase(Locale.ROOT);
        return category.contains("cinematic") || category.contains("video")
                || name.contains("cinema") || name.contains("cinematic")
                || name.contains("vhs") || name.contains("teal")
                || name.contains("709") || name.contains("pana cine");
    }

    private static String sourceLabel(FilmLibrary.Entry entry) {
        String source = entry.source == null
                ? "" : entry.source.trim().toUpperCase(Locale.ROOT);
        return source.isEmpty() ? "?" : source;
    }

    // ------------------------------------------------------------------
    // Liste bağdaştırıcısı
    // ------------------------------------------------------------------

    private final class FilmAdapter extends BaseAdapter {

        @Override public int getCount() { return visible.size(); }

        @Override public Object getItem(int position) { return visible.get(position); }

        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            RowHolder holder;
            if (convertView == null) {
                LinearLayout row = new LinearLayout(FilmPickerActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(18), dp(12), dp(18), dp(12));

                LinearLayout names = new LinearLayout(FilmPickerActivity.this);
                names.setOrientation(LinearLayout.VERTICAL);

                TextView name = text("", 15, c(R.color.lofi_cream), medium());
                name.setMaxLines(2);
                name.setEllipsize(TextUtils.TruncateAt.END);
                names.addView(name, new LinearLayout.LayoutParams(MP, WC));

                TextView meta = text("", 11, c(R.color.lofi_text_secondary), null);
                meta.setMaxLines(1);
                meta.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams metaLp =
                        new LinearLayout.LayoutParams(MP, WC);
                metaLp.topMargin = dp(2);
                names.addView(meta, metaLp);

                row.addView(names, new LinearLayout.LayoutParams(0, WC, 1f));

                TextView tag = text("", 10, c(R.color.lofi_amber), medium());
                tag.setBackgroundResource(R.drawable.bg_chip);
                tag.setPadding(dp(10), dp(4), dp(10), dp(4));
                tag.setLetterSpacing(0.12f);
                LinearLayout.LayoutParams tagLp =
                        new LinearLayout.LayoutParams(WC, WC);
                tagLp.leftMargin = dp(12);
                row.addView(tag, tagLp);

                holder = new RowHolder(name, meta, tag);
                row.setTag(holder);
                convertView = row;
            } else {
                holder = (RowHolder) convertView.getTag();
            }

            Item item = visible.get(position);
            boolean selected = isCurrent(item);
            holder.name.setText(selected ? "✓ " + item.displayName : item.displayName);
            holder.name.setTextColor(c(selected
                    ? R.color.lofi_amber : R.color.lofi_cream));

            String category = item.entry.category == null ? "" : item.entry.category;
            holder.meta.setText(category);
            holder.meta.setVisibility(category.isEmpty() ? View.GONE : View.VISIBLE);
            holder.tag.setText(sourceLabel(item.entry));
            return convertView;
        }
    }

    private static final class RowHolder {
        final TextView name;
        final TextView meta;
        final TextView tag;

        RowHolder(TextView name, TextView meta, TextView tag) {
            this.name = name;
            this.meta = meta;
            this.tag = tag;
        }
    }

    // ------------------------------------------------------------------
    // Ortak yardımcılar
    // ------------------------------------------------------------------

    private TextView text(String value, float sizeSp, int color, Typeface typeface) {
        TextView tv = new TextView(this);
        tv.setText(value);
        tv.setTextSize(sizeSp);
        tv.setTextColor(color);
        if (typeface != null) tv.setTypeface(typeface);
        return tv;
    }

    private Typeface medium() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int c(int resId) {
        return getResources().getColor(resId);
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(24);
    }
}

package amirz.dngprocessor;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import amirz.dngprocessor.params.EditSettings;
import amirz.dngprocessor.params.Looks;
import amirz.dngprocessor.parser.DngDocument;
import amirz.dngprocessor.parser.DngParser;
import amirz.dngprocessor.scheduler.ConversionStatus;
import amirz.dngprocessor.scheduler.DngParseService;
import amirz.dngprocessor.scheduler.DngScanJob;
import amirz.dngprocessor.ui.CompareView;
import amirz.dngprocessor.ui.ColorWheelView;
import amirz.dngprocessor.ui.PreviewSession;
import amirz.dngprocessor.util.LocaleHelper;
import amirz.dngprocessor.util.NotifHandler;
import amirz.dngprocessor.util.Path;
import amirz.dngprocessor.util.Utilities;

import static android.content.pm.PackageManager.PERMISSION_GRANTED;

/**
 * Darkroom: one loaded DNG, a live look preview based on the same v5 output
 * stage as export, and a split comparison against the v5 reference render.
 */
public class MainActivity extends Activity {
    private static final int REQUEST_PERMISSIONS = 1;
    private static final int REQUEST_IMAGE = 2;

    private static final int SEEK_STEPS = 200;

    private final Handler mUi = new Handler(Looper.getMainLooper());
    private final List<Uri> mSelection = new ArrayList<>();

    private PreviewSession mPreview;
    private EditSettings mSettings;
    private DngParser.Options mOptions;
    private Uri mCurrentUri;
    private boolean mBusy;
    private boolean mSyncing;
    private boolean mPermissionRequested;
    private boolean mPermissionDenied;
    private Runnable mPendingRender;
    private int mLocaleGeneration;

    private CompareView mCompare;
    private View mStatusDot;
    private TextView mStatusText;
    private TextView mCompareToggle;
    private View mEmptyPanel;
    private TextView mEmptyTitle;
    private TextView mEmptyBody;
    private TextView mEmptyWatcher;
    private TextView mEmptyAction;
    private View mPreviewLabels;
    private TextView mHoldButton;
    private TextView mOneToOne;
    private TextView mPreviewBadge;
    private ProgressBar mPreviewBusy;
    private TextView mPreviewError;
    private LinearLayout mLookStrip;
    private TextView mLookCustom;
    private LinearLayout mBaseStrip;
    private LinearLayout mPunchStrip;
    private LinearLayout mColorHeader;
    private TextView mColorChevron;
    private LinearLayout mColorContent;
    private LinearLayout mColorModeStrip;
    private LinearLayout mWheelPanel;
    private LinearLayout mSliderPanel;
    private Switch mDenoiseSwitch;
    private TextView mResetLook;
    private TextView mMetaText;
    private TextView mProcessButton;

    private static final int[] WHEEL_LABELS = {
            R.string.wheel_shadows, R.string.wheel_midtones, R.string.wheel_highlights
    };
    private static final int[] HUE_NAMES = {
            R.string.hue_red, R.string.hue_yellow, R.string.hue_green,
            R.string.hue_cyan, R.string.hue_blue, R.string.hue_indigo,
            R.string.hue_violet, R.string.hue_magenta
    };
    private static final int[] HUE_COLORS = {
            0xFFFF5B57, 0xFFE6C84F, 0xFF4FBF6A, 0xFF46BFC4,
            0xFF4F7FE6, 0xFF7A6BE6, 0xFFA45FE0, 0xFFE05FA8
    };
    private final ColorWheelView[] mWheels = new ColorWheelView[EditSettings.WHEEL_COUNT];
    private final SeekBar[] mWheelLight = new SeekBar[EditSettings.WHEEL_COUNT];
    private final TextView[] mWheelLightValue = new TextView[EditSettings.WHEEL_COUNT];
    private final TextView[] mWheelSummary = new TextView[EditSettings.WHEEL_COUNT];
    private final SeekBar[] mHueSeek = new SeekBar[EditSettings.SATURATION_STEPS];
    private final TextView[] mHueValue = new TextView[EditSettings.SATURATION_STEPS];
    /** 0 = wheels, 1 = the old per-hue sliders. */
    private int mColorMode;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocaleHelper.wrap(base));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Preferences.reload(this);
        setContentView(R.layout.activity_darkroom);
        mLocaleGeneration = LocaleHelper.generation();
        NotifHandler.createChannel(this);

        bindViews();
        mSettings = Preferences.editSettings();
        buildLookControls();
        syncControls();
        mPreview = new PreviewSession(this);

        ConversionStatus.setListener(this::updateStatus);
        updateEmptyState();
        updateStatus();

        if (hasPermissions()) {
            DngScanJob.scheduleJob(this);
        }

        if (savedInstanceState != null) {
            String uri = savedInstanceState.getString("current_uri");
            ArrayList<String> saved = savedInstanceState.getStringArrayList("selection");
            if (saved != null) {
                for (String item : saved) {
                    mSelection.add(Uri.parse(item));
                }
            }
            if (uri != null) {
                openPreview(Uri.parse(uri));
            } else {
                updateProcessLabel();
            }
        } else {
            updateProcessLabel();
            handleViewIntent(getIntent());
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleViewIntent(intent);
    }

    private void handleViewIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
            return;
        }
        Uri uri = intent.getData();
        if (uri == null) {
            return;
        }
        if (!hasPermissions()) {
            mSelection.clear();
            updateProcessLabel();
            updateEmptyState();
            return;
        }
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) {
            // A one-shot grant is enough for this session.
        }
        mSelection.clear();
        mSelection.add(uri);
        updateProcessLabel();
        openPreview(uri);
    }

    private void bindViews() {
        mCompare = findViewById(R.id.compareView);
        mStatusDot = findViewById(R.id.statusDot);
        mStatusText = findViewById(R.id.statusText);
        mCompareToggle = findViewById(R.id.compareToggle);
        mEmptyPanel = findViewById(R.id.emptyPanel);
        mEmptyTitle = findViewById(R.id.emptyTitle);
        mEmptyBody = findViewById(R.id.emptyBody);
        mEmptyWatcher = findViewById(R.id.emptyWatcher);
        mEmptyAction = findViewById(R.id.emptyAction);
        mPreviewLabels = findViewById(R.id.previewLabels);
        mHoldButton = findViewById(R.id.holdButton);
        mOneToOne = findViewById(R.id.oneToOne);
        mPreviewBadge = findViewById(R.id.previewBadge);
        mPreviewBusy = findViewById(R.id.previewBusy);
        mPreviewError = findViewById(R.id.previewError);
        mLookStrip = findViewById(R.id.lookStrip);
        mLookCustom = findViewById(R.id.lookCustom);
        mBaseStrip = findViewById(R.id.baseStrip);
        mPunchStrip = findViewById(R.id.punchStrip);
        mColorHeader = findViewById(R.id.colorHeader);
        mColorChevron = findViewById(R.id.colorChevron);
        mColorContent = findViewById(R.id.colorContent);
        mColorModeStrip = findViewById(R.id.colorModeStrip);
        mWheelPanel = findViewById(R.id.wheelPanel);
        mSliderPanel = findViewById(R.id.sliderPanel);
        mDenoiseSwitch = findViewById(R.id.denoiseSwitch);
        mResetLook = findViewById(R.id.resetLook);
        mMetaText = findViewById(R.id.metaText);
        mProcessButton = findViewById(R.id.processButton);

        findViewById(R.id.menuButton).setOnClickListener(this::showMenu);
        findViewById(R.id.openButton).setOnClickListener(v -> openPicker());
        mCompareToggle.setOnClickListener(v -> toggleCompare());
        applyTopBarForWidth();
        mOneToOne.setOnClickListener(v -> {
            boolean enabled = !mCompare.isOneToOne();
            mCompare.setOneToOne(enabled);
            updateOneToOneUi(enabled);
        });
        mCompare.setZoomListener(oneToOne -> updateOneToOneUi(oneToOne));
        mColorHeader.setOnClickListener(v ->
                setColorExpanded(mColorContent.getVisibility() != View.VISIBLE));
        mEmptyAction.setOnClickListener(v -> onEmptyAction());
        mProcessButton.setOnClickListener(v -> processSelection());
        mResetLook.setOnClickListener(v -> resetLook());

        mHoldButton.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    mCompare.setPeekBaseline(true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    mCompare.setPeekBaseline(false);
                    return true;
                default:
                    return false;
            }
        });

        mDenoiseSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (mSyncing) {
                return;
            }
            mSettings.denoiseFactor = checked ? 100 : 0;
            persistAndRender();
        });

        updateCompareUi();
    }

    private void buildLookControls() {
        int[] looks = {
                R.string.look_natural, R.string.look_portra,
                R.string.look_velvia, R.string.look_hp5,
                R.string.look_aerochrome, R.string.look_ir_mono,
                R.string.look_teal_orange
        };
        for (int i = 0; i < looks.length; i++) {
            TextView chip = makeChip(getString(looks[i]), 0);
            final int index = i;
            chip.setOnClickListener(v -> {
                Looks.apply(index, mSettings);
                persistAndRender();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(8));
            mLookStrip.addView(chip, lp);
        }

        // The chip order matches the Base encoding exactly: none, three films,
        // then three channel mixes. Selecting one clears the others by design.
        int[] bases = {
                R.string.base_none, R.string.film_portra,
                R.string.film_velvia, R.string.film_hp5,
                R.string.channel_aerochrome,
                R.string.channel_ir_color, R.string.channel_ir_mono
        };
        for (int i = 0; i < bases.length; i++) {
            TextView chip = makeChip(getString(bases[i]), 0);
            final int index = i;
            chip.setOnClickListener(v -> {
                mSettings.base = index;
                persistAndRender();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(8));
            mBaseStrip.addView(chip, lp);
        }

        int[] punches = {
                R.string.punch_off, R.string.punch_soft,
                R.string.punch_standard, R.string.punch_strong
        };
        for (int i = 0; i < punches.length; i++) {
            TextView chip = makeChip(getString(punches[i]), 0);
            final int index = i;
            if (isCompactTopBar()) {
                // Four equal slots get narrow on 320-360dp phones; 10sp with
                // reduced padding keeps labels such as СТАНДАРТ on one line.
                chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
                chip.setLetterSpacing(0.08f);
                chip.setTypeface(android.graphics.Typeface.create("sans-serif-condensed",
                        android.graphics.Typeface.BOLD));
                chip.setMaxLines(1);
                chip.setAllCaps(true);
                chip.setPadding(dp(10), dp(10), dp(10), dp(10));
            }
            chip.setGravity(android.view.Gravity.CENTER);
            chip.setOnClickListener(v -> {
                mSettings.punch = index;
                persistAndRender();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                lp.setMarginStart(dp(8));
            }
            mPunchStrip.addView(chip, lp);
        }

        for (int i = 0; i < 2; i++) {
            final int mode = i;
            TextView chip = makeChip(getString(i == 0
                    ? R.string.color_mode_wheels : R.string.color_mode_sliders), 0);
            chip.setGravity(android.view.Gravity.CENTER);
            chip.setOnClickListener(v -> {
                mColorMode = mode;
                updateColorMode();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                lp.setMarginStart(dp(8));
            }
            mColorModeStrip.addView(chip, lp);
        }

        for (int i = 0; i < EditSettings.WHEEL_COUNT; i++) {
            final int index = i;
            LinearLayout block = new LinearLayout(this);
            block.setOrientation(LinearLayout.VERTICAL);
            block.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
            block.setPadding(0, dp(8), 0, dp(10));

            if (i > 0) {
                View divider = new View(this);
                divider.setBackgroundColor(getColor(R.color.line));
                mWheelPanel.addView(divider, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
            }

            TextView label = new TextView(this);
            label.setText(WHEEL_LABELS[i]);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            label.setTextColor(getColor(R.color.text));
            label.setAllCaps(true);
            label.setLetterSpacing(0.12f);
            label.setGravity(android.view.Gravity.CENTER);
            label.setTypeface(android.graphics.Typeface.create("sans-serif-condensed",
                    android.graphics.Typeface.BOLD));
            block.addView(label, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView summary = new TextView(this);
            summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            summary.setTextColor(getColor(R.color.text_faint));
            summary.setTypeface(android.graphics.Typeface.MONOSPACE);
            summary.setGravity(android.view.Gravity.CENTER);
            summary.setText(wheelSummary(mSettings.wheelHue[i], mSettings.wheelSat[i]));
            block.addView(summary);

            ColorWheelView wheel = new ColorWheelView(this);
            LinearLayout.LayoutParams wheelLp = new LinearLayout.LayoutParams(dp(190), dp(190));
            wheelLp.topMargin = dp(8);
            wheel.setLayoutParams(wheelLp);
            wheel.setColor(mSettings.wheelHue[i], mSettings.wheelSat[i]);
            wheel.setListener((hue, saturation, committed) -> {
                mSettings.wheelHue[index] = hue;
                mSettings.wheelSat[index] = saturation;
                mWheelSummary[index].setText(wheelSummary(hue, saturation));
                if (committed) {
                    persistAndRender();
                } else {
                    schedulePreview();
                }
            });
            block.addView(wheel);

            LinearLayout lightRow = new LinearLayout(this);
            lightRow.setOrientation(LinearLayout.HORIZONTAL);
            lightRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
            lightRow.setPadding(dp(4), dp(4), dp(4), 0);

            TextView lightLabel = new TextView(this);
            lightLabel.setText(R.string.wheel_light_label);
            lightLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            lightLabel.setTextColor(getColor(R.color.text_dim));
            lightLabel.setAllCaps(true);
            lightLabel.setLetterSpacing(0.1f);
            lightRow.addView(lightLabel, new LinearLayout.LayoutParams(dp(48),
                    ViewGroup.LayoutParams.WRAP_CONTENT));

            SeekBar light = new SeekBar(this);
            light.setMax(SEEK_STEPS);
            light.setProgress(100 + Math.round(mSettings.wheelLum[i] * 100));
            light.setMinimumHeight(dp(34));
            LinearLayout.LayoutParams lightLp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lightRow.addView(light, lightLp);

            TextView lightValue = new TextView(this);
            lightValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            lightValue.setTypeface(android.graphics.Typeface.MONOSPACE);
            lightValue.setTextColor(getColor(R.color.text));
            lightValue.setGravity(android.view.Gravity.END);
            lightValue.setIncludeFontPadding(false);
            lightValue.setText(String.format(Locale.US, "%+.2f", mSettings.wheelLum[i]));
            LinearLayout.LayoutParams lightValueLp = new LinearLayout.LayoutParams(dp(48),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lightRow.addView(lightValue, lightValueLp);

            light.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    float v = (progress - 100) / 100f;
                    mSettings.wheelLum[index] = v;
                    mWheelLightValue[index].setText(String.format(Locale.US, "%+.2f", v));
                    if (fromUser && !mSyncing) {
                        schedulePreview();
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar bar) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar bar) {
                    if (!mSyncing) {
                        persistAndRender();
                    }
                }
            });

            block.addView(lightRow);
            mWheels[i] = wheel;
            mWheelLight[i] = light;
            mWheelLightValue[i] = lightValue;
            mWheelSummary[i] = summary;
            mWheelPanel.addView(block, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        for (int i = 0; i < EditSettings.SATURATION_STEPS; i++) {
            final int index = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(2), 0, dp(2));

            View swatch = new View(this);
            LinearLayout.LayoutParams swatchLp = new LinearLayout.LayoutParams(dp(4), dp(24));
            swatchLp.setMarginEnd(dp(10));
            swatch.setBackgroundColor(HUE_COLORS[i]);
            row.addView(swatch, swatchLp);

            TextView name = new TextView(this);
            name.setText(HUE_NAMES[i]);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            name.setTextColor(getColor(R.color.text_dim));
            name.setAllCaps(true);
            name.setLetterSpacing(0.1f);
            name.setMaxLines(1);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(dp(92),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            row.addView(name, nameLp);

            SeekBar seek = new SeekBar(this);
            seek.setMax(SEEK_STEPS);
            seek.setProgress((int) Math.round(mSettings.saturationMap[i] * 100));
            seek.setMinimumHeight(dp(38));
            ColorStateList hue = ColorStateList.valueOf(HUE_COLORS[i]);
            seek.setProgressTintList(hue);
            seek.setThumbTintList(hue);
            LinearLayout.LayoutParams seekLp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            row.addView(seek, seekLp);

            TextView value = new TextView(this);
            value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            value.setTypeface(android.graphics.Typeface.MONOSPACE);
            value.setTextColor(getColor(R.color.text));
            value.setGravity(android.view.Gravity.END);
            value.setText(String.format(Locale.US, "%.2f", mSettings.saturationMap[i]));
            LinearLayout.LayoutParams valueLp = new LinearLayout.LayoutParams(dp(44),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            row.addView(value, valueLp);

            seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    float v = progress / 100f;
                    mSettings.saturationMap[index] = v;
                    mHueValue[index].setText(String.format(Locale.US, "%.2f", v));
                    if (fromUser && !mSyncing) {
                        schedulePreview();
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar bar) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar bar) {
                    if (!mSyncing) {
                        persistAndRender();
                    }
                }
            });

            mHueSeek[i] = seek;
            mHueValue[i] = value;
            mSliderPanel.addView(row);
        }

        updateColorMode();
        setColorExpanded(false);
    }

    private TextView makeChip(String text, int unused) {
        TextView chip = new TextView(this);
        chip.setText(text);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        chip.setAllCaps(true);
        chip.setLetterSpacing(0.12f);
        chip.setGravity(android.view.Gravity.CENTER);
        chip.setTextColor(getResources().getColorStateList(R.color.chip_text));
        chip.setBackgroundResource(R.drawable.bg_chip);
        chip.setPadding(dp(15), dp(10), dp(15), dp(10));
        chip.setClickable(true);
        chip.setFocusable(true);
        return chip;
    }

    private void updateLookSelection() {
        int look = Looks.match(mSettings);
        mLookCustom.setVisibility(look < 0 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < mLookStrip.getChildCount(); i++) {
            mLookStrip.getChildAt(i).setSelected(i == look);
        }
        for (int i = 0; i < mBaseStrip.getChildCount(); i++) {
            mBaseStrip.getChildAt(i).setSelected(i == mSettings.base);
        }
        for (int i = 0; i < mPunchStrip.getChildCount(); i++) {
            mPunchStrip.getChildAt(i).setSelected(i == mSettings.punch);
        }
    }

    private void updateColorMode() {
        for (int i = 0; i < mColorModeStrip.getChildCount(); i++) {
            mColorModeStrip.getChildAt(i).setSelected(i == mColorMode);
        }
        mWheelPanel.setVisibility(mColorMode == 0 ? View.VISIBLE : View.GONE);
        mSliderPanel.setVisibility(mColorMode == 1 ? View.VISIBLE : View.GONE);
    }

    private void setColorExpanded(boolean expanded) {
        mColorContent.setVisibility(expanded ? View.VISIBLE : View.GONE);
        mColorChevron.setText(expanded ? "▾" : "▸");
        mColorHeader.setContentDescription(getString(expanded
                ? R.string.color_collapse : R.string.color_expand));
    }

    private static String wheelSummary(float hue, float saturation) {
        int degrees = Math.round(((hue % 360f) + 360f) % 360f) % 360;
        int percent = Math.round(Math.max(0f, Math.min(1f, saturation)) * 100f);
        return String.format(Locale.US, "%d° / %d%%", degrees, percent);
    }

    private void syncControls() {
        mSyncing = true;
        updateLookSelection();
        for (int i = 0; i < EditSettings.WHEEL_COUNT; i++) {
            if (mWheels[i] == null) {
                continue;
            }
            mWheels[i].setColor(mSettings.wheelHue[i], mSettings.wheelSat[i]);
            float lum = mSettings.wheelLum[i];
            mWheelLight[i].setProgress(100 + Math.round(lum * 100));
            mWheelLightValue[i].setText(String.format(Locale.US, "%+.2f", lum));
            mWheelSummary[i].setText(wheelSummary(
                    mSettings.wheelHue[i], mSettings.wheelSat[i]));
        }
        for (int i = 0; i < EditSettings.SATURATION_STEPS; i++) {
            if (mHueSeek[i] == null) {
                continue;
            }
            float value = mSettings.saturationMap[i];
            mHueSeek[i].setProgress((int) Math.round(value * 100));
            mHueValue[i].setText(String.format(Locale.US, "%.2f", value));
        }
        mDenoiseSwitch.setChecked(mSettings.denoiseFactor > 0);
        mSyncing = false;
    }

    private void schedulePreview() {
        if (mPendingRender != null) {
            mUi.removeCallbacks(mPendingRender);
        }
        mPendingRender = () -> {
            mPendingRender = null;
            if (!mBusy && mCurrentUri != null) {
                mPreview.update(mSettings);
            }
        };
        mUi.postDelayed(mPendingRender, 16);
    }

    private void persistAndRender() {
        Preferences.saveEditSettings(this, mSettings);
        updateLookSelection();
        if (!mBusy && mCurrentUri != null) {
            mPreview.update(mSettings);
        }
    }

    private void resetLook() {
        mSettings = Preferences.v5Baseline();
        Preferences.saveEditSettings(this, mSettings);
        syncControls();
        if (!mBusy && mCurrentUri != null) {
            mPreview.update(mSettings);
        }
    }

    private void toggleCompare() {
        boolean enabled = !mCompare.isCompareEnabled();
        mCompare.setCompareEnabled(enabled);
        updateCompareUi();
    }

    private void updateCompareUi() {
        boolean comparison = mCompare.hasImage() && mCompare.hasBaseline();
        boolean visible = comparison && mCompare.isCompareEnabled();
        mPreviewLabels.setVisibility(visible ? View.VISIBLE : View.GONE);
        mHoldButton.setVisibility(comparison ? View.VISIBLE : View.GONE);
        mCompareToggle.setEnabled(comparison);
        mCompareToggle.setAlpha(comparison ? 1f : 0.4f);
        mCompareToggle.setTextColor(getColor(
                mCompare.isCompareEnabled() ? R.color.accent : R.color.text_dim));
    }

    private void updateOneToOneUi(boolean oneToOne) {
        mOneToOne.setSelected(oneToOne);
        mOneToOne.setText(oneToOne ? R.string.action_fit : R.string.action_one_to_one);
        mOneToOne.setContentDescription(getString(oneToOne
                ? R.string.action_fit_desc : R.string.action_one_to_one_desc));
    }

    private void openPreview(Uri uri) {
        String name;
        try {
            name = Path.getFileFromUri(this, uri);
        } catch (Exception e) {
            name = uri.getLastPathSegment();
        }
        mCurrentUri = uri;
        mOptions = DngParser.Options.fromPreferences();
        mBusy = true;
        mEmptyPanel.setVisibility(View.GONE);
        mPreviewError.setVisibility(View.GONE);
        mPreviewBusy.setVisibility(View.VISIBLE);
        mCompare.setBitmaps(null, null);
        mCompare.setVisibility(View.GONE);
        mHoldButton.setVisibility(View.GONE);
        mOneToOne.setVisibility(View.GONE);
        mPreviewBadge.setVisibility(View.GONE);
        mPreviewLabels.setVisibility(View.GONE);
        mCompare.resetView();
        updateOneToOneUi(false);
        updateCompareUi();
        setControlsEnabled(false);
        mProcessButton.setEnabled(false);

        mPreview.open(uri, name, mOptions, mSettings, new PreviewSession.Listener() {
            @Override
            public void onPreview(DngDocument document, Bitmap edited, Bitmap baseline) {
                mBusy = false;
                mPreviewBusy.setVisibility(View.GONE);
                mPreviewError.setVisibility(View.GONE);
                mCompare.setBitmaps(edited, baseline);
                mCompare.setVisibility(View.VISIBLE);
                mOneToOne.setVisibility(View.VISIBLE);
                mPreviewBadge.setVisibility(View.VISIBLE);
                setControlsEnabled(true);
                updateCompareUi();
                float mp = document.cropWidth * document.cropHeight / 1_000_000f;
                mMetaText.setText(getString(R.string.meta_mp,
                        document.cropWidth, document.cropHeight, mp));
                updateProcessLabel();
            }

            @Override
            public void onPreviewError(String message) {
                mBusy = false;
                mPreviewBusy.setVisibility(View.GONE);
                mPreviewError.setText(message);
                mPreviewError.setVisibility(View.VISIBLE);
                mOneToOne.setVisibility(View.GONE);
                mCompare.setVisibility(View.GONE);
                updateCompareUi();
                setControlsEnabled(false);
                mProcessButton.setEnabled(false);
            }
        });
    }

    /**
     * On narrow phones the fixed top-bar actions no longer fit if the
     * WATCHING label is shown; keep the status dot but drop the word so the
     * overflow menu stays reachable.
     */
    private void applyTopBarForWidth() {
        mStatusText.setVisibility(isCompactTopBar() ? View.GONE : View.VISIBLE);
    }

    private boolean isCompactTopBar() {
        android.content.res.Configuration configuration =
                getResources().getConfiguration();
        return configuration.screenWidthDp < 380 || configuration.fontScale > 1.15f;
    }

    private void processSelection() {
        if (mSelection.isEmpty()) {
            return;
        }
        Preferences.saveEditSettings(this, mSettings);
        for (Uri uri : mSelection) {
            DngParseService.runForUri(this, uri);
        }
        Toast.makeText(this, getString(R.string.toast_queued, mSelection.size()),
                Toast.LENGTH_SHORT).show();
    }

    private void updateProcessLabel() {
        int count = mSelection.size();
        mProcessButton.setText(count > 1
                ? getString(R.string.action_process_n, count)
                : getString(R.string.action_process));
        mProcessButton.setEnabled(count > 0 && !mBusy);
    }

    private void setControlsEnabled(boolean enabled) {
        setEnabledRecursive(mLookStrip, enabled);
        setEnabledRecursive(mBaseStrip, enabled);
        setEnabledRecursive(mPunchStrip, enabled);
        setEnabledRecursive(mColorContent, enabled);
        mDenoiseSwitch.setEnabled(enabled);
        mResetLook.setEnabled(enabled);
        mResetLook.setAlpha(enabled ? 1f : 0.4f);
    }

    private void setEnabledRecursive(View view, boolean enabled) {
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1f : 0.4f);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                setEnabledRecursive(group.getChildAt(i), enabled);
            }
        }
    }

    private void updateEmptyState() {
        if (mCurrentUri == null || !hasPermissions()) {
            setControlsEnabled(false);
        }
        if (!hasPermissions()) {
            mEmptyTitle.setText(R.string.empty_permission_title);
            mEmptyBody.setText(R.string.empty_permission_body);
            mEmptyWatcher.setVisibility(View.GONE);
            mEmptyAction.setText(R.string.action_grant);
            mEmptyPanel.setVisibility(View.VISIBLE);
            return;
        }

        mEmptyTitle.setText(R.string.empty_title);
        mEmptyBody.setText(R.string.empty_subtitle);
        mEmptyAction.setText(R.string.action_open);
        boolean background = Preferences.global().backgroundProcess.get();
        mEmptyWatcher.setText(background && DngScanJob.isScheduled(this)
                ? R.string.empty_watcher_on : R.string.empty_watcher_off);
        mEmptyWatcher.setVisibility(View.VISIBLE);
        if (mCurrentUri == null) {
            mEmptyPanel.setVisibility(View.VISIBLE);
        }
    }

    private void onEmptyAction() {
        if (!hasPermissions()) {
            if (mPermissionDenied) {
                openAppSettings();
            } else {
                requestStoragePermission();
            }
            return;
        }
        openPicker();
    }

    private void openAppSettings() {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null));
        startActivity(intent);
    }

    private void requestStoragePermission() {
        mPermissionRequested = true;
        requestPermissions(new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE},
                REQUEST_PERMISSIONS);
    }

    private boolean hasPermissions() {
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_PERMISSIONS) {
            if (grantResults.length > 0 && grantResults[0] == PERMISSION_GRANTED) {
                mPermissionDenied = false;
                DngScanJob.scheduleJob(this);
                updateEmptyState();
            } else {
                mPermissionDenied = true;
                Toast.makeText(this, R.string.toast_permission_denied, Toast.LENGTH_SHORT).show();
                updateEmptyState();
                mEmptyAction.setText(R.string.action_settings);
            }
        }
    }

    private void openPicker() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        picker.setType(Path.MIME_RAW);
        picker.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(picker, REQUEST_IMAGE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_IMAGE || resultCode != RESULT_OK || data == null) {
            return;
        }

        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                uris.add(clip.getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) {
            return;
        }

        for (Uri uri : uris) {
            try {
                getContentResolver().takePersistableUriPermission(uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException ignored) {
                // MediaStore grants may not be persistable; reading still works.
            }
        }

        mSelection.clear();
        mSelection.addAll(uris);
        updateProcessLabel();
        openPreview(uris.get(0));
    }

    private void showMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 5, 0, R.string.action_open);
        menu.getMenu().add(0, 1, 1, R.string.action_settings);
        menu.getMenu().add(0, 2, 2, R.string.menu_queue);
        menu.getMenu().add(0, 3, 3, R.string.menu_reprocess);
        menu.getMenu().add(0, 4, 4, R.string.menu_about);
        menu.setOnMenuItemClickListener(this::onMenuItem);
        menu.show();
    }

    private boolean onMenuItem(MenuItem item) {
        switch (item.getItemId()) {
            case 5:
                openPicker();
                return true;
            case 1:
                startActivity(new Intent(this, SettingsActivity.class));
                return true;
            case 2:
                showQueue();
                return true;
            case 3:
                reprocessLast();
                return true;
            case 4:
                new AlertDialog.Builder(this)
                        .setTitle(R.string.about_title)
                        .setMessage(R.string.about_body)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
                return true;
        }
        return false;
    }

    private void showQueue() {
        List<ConversionStatus.Entry> entries = ConversionStatus.entries();
        if (entries.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.queue_title)
                    .setMessage(R.string.queue_empty)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }

        StringBuilder text = new StringBuilder();
        for (ConversionStatus.Entry entry : entries) {
            text.append(entry.name)
                    .append("  ·  ")
                    .append(stateLabel(entry.state));
            if (entry.state == ConversionStatus.State.WORKING && entry.max > 0) {
                text.append("  ").append(entry.step).append("/").append(entry.max);
            }
            if (entry.message != null) {
                text.append('\n').append(entry.message);
            }
            text.append('\n');
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.queue_title)
                .setMessage(text.toString().trim())
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private String stateLabel(ConversionStatus.State state) {
        switch (state) {
            case WORKING:
                return getString(R.string.queue_state_working);
            case DONE:
                return getString(R.string.queue_state_done);
            case ERROR:
                return getString(R.string.queue_state_error);
            default:
                return getString(R.string.queue_state_waiting);
        }
    }

    private void reprocessLast() {
        String uri = Utilities.prefs(this).getString(
                getString(R.string.pref_reprocess), "");
        if (uri == null || uri.isEmpty()) {
            Toast.makeText(this, R.string.toast_no_recent, Toast.LENGTH_SHORT).show();
            return;
        }
        Uri parsed = Uri.parse(uri);
        mSelection.clear();
        mSelection.add(parsed);
        updateProcessLabel();
        openPreview(parsed);
    }

    private void updateStatus() {
        ConversionStatus.Entry current = ConversionStatus.current();
        if (current != null) {
            setStatus(R.string.status_processing, R.color.warn);
            return;
        }

        if (!hasPermissions()) {
            setStatus(R.string.status_setup, R.color.err);
            return;
        }

        boolean watching = Preferences.global().backgroundProcess.get()
                && DngScanJob.isScheduled(this);
        if (watching) {
            setStatus(R.string.status_watching, R.color.ok);
        } else {
            setStatus(R.string.status_idle, R.color.text_faint);
        }
    }

    private void setStatus(int textRes, int colorRes) {
        mStatusText.setText(textRes);
        mStatusDot.setBackgroundTintList(ColorStateList.valueOf(getColor(colorRes)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mLocaleGeneration != LocaleHelper.generation()) {
            mLocaleGeneration = LocaleHelper.generation();
            recreate();
            return;
        }
        Preferences.reload(this);
        mSettings = Preferences.editSettings();
        syncControls();
        updateEmptyState();
        updateStatus();

        if (mCurrentUri != null && !mBusy) {
            DngParser.Options options = DngParser.Options.fromPreferences();
            boolean parseChanged = mOptions != null
                    && (mOptions.forwardMatrix != options.forwardMatrix
                    || mOptions.gainMap != options.gainMap);
            if (parseChanged) {
                openPreview(mCurrentUri);
            } else {
                mPreview.update(mSettings);
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mPendingRender != null) {
            mUi.removeCallbacks(mPendingRender);
            mPendingRender = null;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ConversionStatus.setListener(null);
        mPreview.close();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (mCurrentUri != null) {
            outState.putString("current_uri", mCurrentUri.toString());
        }
        ArrayList<String> selection = new ArrayList<>();
        for (Uri uri : mSelection) {
            selection.add(uri.toString());
        }
        outState.putStringArrayList("selection", selection);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

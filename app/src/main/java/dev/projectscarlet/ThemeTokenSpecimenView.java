package dev.projectscarlet;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.color.MaterialColors;

import dev.projectscarlet.theme.ScarletTheme;

/**
 * Honest Material 3 token &amp; style specimen view for Theme Studio.
 *
 * <p>Displays labeled color swatch pills and real Android views styled live using
 * {@link ScarletTheme}'s production shape, border, surface opacity, spacing, and
 * typography resolvers. This is intentionally a token specimen—not a mock Netflix screen.
 */
public final class ThemeTokenSpecimenView extends LinearLayout {

    private static final int SWATCH_COUNT = 8;

    private final View[] swatchDots = new View[SWATCH_COUNT];
    private final LinearLayout stageContainer;
    private final LinearLayout surfaceCard;
    private final TextView sampleTitle;
    private final TextView sampleMetrics;
    private final LinearLayout componentRow;
    private final TextView accentButtonSample;
    private final TextView surfaceChipSample;

    private final int pillSurfaceColor;
    private final int pillOutlineColor;
    private final int pillTextColor;

    private ScarletTheme theme = ScarletTheme.defaultTheme();

    public ThemeTokenSpecimenView(Context context) {
        this(context, null);
    }

    public ThemeTokenSpecimenView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public ThemeTokenSpecimenView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setOrientation(VERTICAL);

        pillSurfaceColor = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFF2B2426);
        pillOutlineColor = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOutlineVariant, 0xFF524344);
        pillTextColor = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurface, 0xFFF0DEDE);

        // 1. Horizontal row of labeled color swatch pills
        HorizontalScrollView swatchScroll = new HorizontalScrollView(context);
        swatchScroll.setHorizontalScrollBarEnabled(false);
        swatchScroll.setClipToPadding(false);
        swatchScroll.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);

        LinearLayout swatchRow = new LinearLayout(context);
        swatchRow.setOrientation(HORIZONTAL);
        swatchRow.setGravity(Gravity.CENTER_VERTICAL);

        int[] pillLabelRes = new int[]{
                R.string.specimen_swatch_background,
                R.string.specimen_swatch_surface,
                R.string.specimen_swatch_elevated,
                R.string.specimen_swatch_primary,
                R.string.specimen_swatch_accent,
                R.string.specimen_swatch_border,
                R.string.specimen_swatch_text,
                R.string.specimen_swatch_muted
        };

        int pillGapPx = dpToPx(6f);
        for (int i = 0; i < SWATCH_COUNT; i++) {
            LinearLayout pill = buildSwatchPill(context, context.getString(pillLabelRes[i]), i);
            LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                lp.setMarginStart(pillGapPx);
            }
            swatchRow.addView(pill, lp);
        }
        swatchScroll.addView(swatchRow, new HorizontalScrollView.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        addView(swatchScroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 2. Real Android view stage styled live by theme tokens
        stageContainer = new LinearLayout(context);
        stageContainer.setOrientation(VERTICAL);
        LayoutParams stageLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        stageLp.topMargin = dpToPx(12f);
        addView(stageContainer, stageLp);

        surfaceCard = new LinearLayout(context);
        surfaceCard.setOrientation(VERTICAL);
        stageContainer.addView(surfaceCard, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        sampleTitle = new TextView(context);
        sampleTitle.setText(R.string.theme_specimen_type_title);
        sampleTitle.setMaxLines(2);
        surfaceCard.addView(sampleTitle, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        sampleMetrics = new TextView(context);
        sampleMetrics.setMaxLines(2);
        surfaceCard.addView(sampleMetrics, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        componentRow = new LinearLayout(context);
        componentRow.setOrientation(HORIZONTAL);
        componentRow.setGravity(Gravity.CENTER_VERTICAL);
        surfaceCard.addView(componentRow, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        accentButtonSample = new TextView(context);
        accentButtonSample.setText(R.string.theme_specimen_accent_button);
        accentButtonSample.setGravity(Gravity.CENTER);
        accentButtonSample.setSingleLine(true);
        componentRow.addView(accentButtonSample, new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        surfaceChipSample = new TextView(context);
        surfaceChipSample.setGravity(Gravity.CENTER);
        surfaceChipSample.setSingleLine(true);
        componentRow.addView(surfaceChipSample, new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        applyTheme();
    }

    public void setTheme(@Nullable ScarletTheme newTheme) {
        this.theme = newTheme != null ? newTheme : ScarletTheme.defaultTheme();
        applyTheme();
    }

    private LinearLayout buildSwatchPill(Context context, String label, int index) {
        LinearLayout pill = new LinearLayout(context);
        pill.setOrientation(HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        int padH = dpToPx(8f);
        int padV = dpToPx(5f);
        pill.setPadding(padH, padV, padH, padV);

        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setShape(GradientDrawable.RECTANGLE);
        pillBg.setCornerRadius(dpToPxF(14f));
        pillBg.setColor(pillSurfaceColor);
        pillBg.setStroke(Math.max(1, dpToPx(1f)), pillOutlineColor);
        pill.setBackground(pillBg);

        View dot = new View(context);
        int dotSize = dpToPx(12f);
        pill.addView(dot, new LayoutParams(dotSize, dotSize));
        swatchDots[index] = dot;

        TextView text = new TextView(context);
        text.setText(label);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        text.setTextColor(pillTextColor);
        text.setSingleLine(true);
        LayoutParams textLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        textLp.setMarginStart(dpToPx(6f));
        pill.addView(text, textLp);

        return pill;
    }

    private void applyTheme() {
        ScarletTheme t = this.theme;

        // Update 8 labeled color swatches
        int[] swatchColors = new int[]{
                t.colors.background,
                t.colors.surface,
                t.colors.surfaceHigh,
                t.colors.accent,
                t.colors.scrubber,
                t.colors.border,
                t.colors.textPrimary,
                t.colors.textSecondary
        };
        int dotStrokePx = Math.max(1, dpToPx(1f));
        for (int i = 0; i < SWATCH_COUNT; i++) {
            GradientDrawable dotDrawable = new GradientDrawable();
            dotDrawable.setShape(GradientDrawable.OVAL);
            dotDrawable.setColor(0xFF000000 | (swatchColors[i] & 0x00FFFFFF));
            dotDrawable.setStroke(dotStrokePx, pillOutlineColor);
            swatchDots[i].setBackground(dotDrawable);
        }

        // Stage container (background token + spacing-scaled padding)
        int stagePad = dpToPx(t.resolveSpacingDp(10f));
        stageContainer.setPadding(stagePad, stagePad, stagePad, stagePad);
        GradientDrawable stageBg = new GradientDrawable();
        stageBg.setShape(GradientDrawable.RECTANGLE);
        stageBg.setCornerRadius(dpToPxF(16f));
        stageBg.setColor(t.colors.background);
        stageBg.setStroke(Math.max(1, dpToPx(1f)), t.colors.border);
        stageContainer.setBackground(stageBg);

        // Surface card (real GradientDrawable with cornerRadiusScale, borderWidthScale, surfaceOpacity over checkerboard)
        float cardRadiusPx = dpToPxF(t.resolveBorderRadiusDp(12f));
        float borderDp = t.resolveBorderWidthDp(1.5f);
        int borderPx = borderDp <= 0.0f ? 0 : Math.max(1, dpToPx(borderDp));
        boolean lightStage = ScarletTheme.bestOnColor(t.colors.background) != 0xFFFFFFFF;

        int surfaceWithOpacity = ScarletTheme.applySurfaceOpacity(
                0xFF000000, t.colors.surface, t.shapes.surfaceOpacity);
        GradientDrawable cardFill = new GradientDrawable();
        cardFill.setShape(GradientDrawable.RECTANGLE);
        cardFill.setCornerRadius(cardRadiusPx);
        cardFill.setColor(surfaceWithOpacity);
        if (borderPx > 0) {
            cardFill.setStroke(borderPx, t.colors.border);
        }

        CheckerboardDrawable cardChecker = new CheckerboardDrawable(
                dpToPx(6f), cardRadiusPx, lightStage);
        surfaceCard.setBackground(new LayerDrawable(new Drawable[]{cardChecker, cardFill}));
        int cardPad = dpToPx(t.resolveSpacingDp(12f));
        surfaceCard.setPadding(cardPad, cardPad, cardPad, cardPad);

        // Typography samples
        float titleSp = t.resolveFontSizeSp(15f);
        float bodySp = t.resolveFontSizeSp(12f);
        float controlSp = t.resolveFontSizeSp(12f);

        sampleTitle.setTextColor(t.colors.textPrimary);
        sampleTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, titleSp);
        sampleTitle.setTypeface(resolveTypeface(t.typography.fontFamily, t.resolveFontWeight(600)));
        sampleTitle.setLetterSpacing(t.typography.letterSpacingSp / Math.max(1f, titleSp));

        int opacityPct = Math.round(t.shapes.surfaceOpacity * 100f);
        sampleMetrics.setText(getContext().getString(
                R.string.theme_specimen_metrics_format,
                t.shapes.cornerRadiusScale,
                t.shapes.borderWidthScale,
                opacityPct,
                t.layout.spacingScale
        ));
        sampleMetrics.setTextColor(t.colors.textSecondary);
        sampleMetrics.setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySp);
        sampleMetrics.setTypeface(resolveTypeface(t.typography.fontFamily, t.resolveFontWeight(400)));
        sampleMetrics.setLetterSpacing(t.typography.letterSpacingSp / Math.max(1f, bodySp));
        LayoutParams metricsLp = (LayoutParams) sampleMetrics.getLayoutParams();
        metricsLp.topMargin = dpToPx(t.resolveSpacingDp(4f));
        sampleMetrics.setLayoutParams(metricsLp);

        LayoutParams rowLp = (LayoutParams) componentRow.getLayoutParams();
        rowLp.topMargin = dpToPx(t.resolveSpacingDp(10f));
        componentRow.setLayoutParams(rowLp);

        // Accent button specimen
        float controlRadiusPx = dpToPxF(t.resolveBorderRadiusDp(10f));
        GradientDrawable accentBtnBg = new GradientDrawable();
        accentBtnBg.setShape(GradientDrawable.RECTANGLE);
        accentBtnBg.setCornerRadius(controlRadiusPx);
        accentBtnBg.setColor(t.colors.accent);
        accentButtonSample.setBackground(accentBtnBg);
        accentButtonSample.setTextColor(t.colors.onAccent);
        accentButtonSample.setTextSize(TypedValue.COMPLEX_UNIT_SP, controlSp);
        accentButtonSample.setTypeface(resolveTypeface(t.typography.fontFamily, t.resolveFontWeight(600)));
        accentButtonSample.setLetterSpacing(t.typography.letterSpacingSp / Math.max(1f, controlSp));
        int btnPadH = dpToPx(t.resolveSpacingDp(12f));
        int btnPadV = dpToPx(t.resolveSpacingDp(7f));
        accentButtonSample.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);

        // Translucent surface chip specimen (checkerboard backdrop reveals surfaceOpacity immediately)
        int chipSurfaceWithOpacity = ScarletTheme.applySurfaceOpacity(
                0xFF000000, t.colors.surfaceHigh, t.shapes.surfaceOpacity);
        GradientDrawable chipFill = new GradientDrawable();
        chipFill.setShape(GradientDrawable.RECTANGLE);
        chipFill.setCornerRadius(controlRadiusPx);
        chipFill.setColor(chipSurfaceWithOpacity);
        if (borderPx > 0) {
            chipFill.setStroke(borderPx, t.colors.border);
        }
        CheckerboardDrawable chipChecker = new CheckerboardDrawable(
                dpToPx(5f), controlRadiusPx, lightStage);
        surfaceChipSample.setBackground(new LayerDrawable(new Drawable[]{chipChecker, chipFill}));
        surfaceChipSample.setText(getContext().getString(
                R.string.theme_specimen_surface_chip_format, opacityPct));
        surfaceChipSample.setTextColor(t.colors.textPrimary);
        surfaceChipSample.setTextSize(TypedValue.COMPLEX_UNIT_SP, controlSp);
        surfaceChipSample.setTypeface(resolveTypeface(t.typography.fontFamily, t.resolveFontWeight(500)));
        surfaceChipSample.setLetterSpacing(t.typography.letterSpacingSp / Math.max(1f, controlSp));
        int chipPadH = dpToPx(t.resolveSpacingDp(10f));
        surfaceChipSample.setPadding(chipPadH, btnPadV, chipPadH, btnPadV);

        LayoutParams chipLp = (LayoutParams) surfaceChipSample.getLayoutParams();
        chipLp.setMarginStart(dpToPx(t.resolveSpacingDp(8f)));
        surfaceChipSample.setLayoutParams(chipLp);
    }

    private static Typeface resolveTypeface(ScarletTheme.Typography.FontFamily family, int weight) {
        Typeface base;
        switch (family) {
            case SANS_SERIF:
                base = Typeface.SANS_SERIF;
                break;
            case SERIF:
                base = Typeface.SERIF;
                break;
            case MONOSPACE:
                base = Typeface.MONOSPACE;
                break;
            case CURSIVE:
                base = Typeface.create("cursive", Typeface.NORMAL);
                break;
            case DEFAULT:
            default:
                base = Typeface.DEFAULT;
                break;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return Typeface.create(base, weight, false);
        }
        return Typeface.create(base, weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
    }

    private int dpToPx(float dp) {
        return Math.round(dpToPxF(dp));
    }

    private float dpToPxF(float dp) {
        return dp * getResources().getDisplayMetrics().density;
    }

    /** Subtle rounded checkerboard backdrop to make surface opacity immediately visible. */
    private static final class CheckerboardDrawable extends Drawable {
        private final int cellPx;
        private final float cornerRadiusPx;
        private final Paint lightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint darkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clipPath = new Path();
        private final RectF boundsF = new RectF();

        CheckerboardDrawable(int cellPx, float cornerRadiusPx, boolean lightTheme) {
            this.cellPx = Math.max(4, cellPx);
            this.cornerRadiusPx = Math.max(0f, cornerRadiusPx);
            if (lightTheme) {
                lightPaint.setColor(0xFFECECEC);
                darkPaint.setColor(0xFFD2D2D2);
            } else {
                lightPaint.setColor(0xFF424242);
                darkPaint.setColor(0xFF282828);
            }
        }

        @Override
        protected void onBoundsChange(@NonNull Rect bounds) {
            super.onBoundsChange(bounds);
            boundsF.set(bounds);
            clipPath.reset();
            clipPath.addRoundRect(boundsF, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW);
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.isEmpty()) {
                return;
            }
            int save = canvas.save();
            canvas.clipPath(clipPath);
            for (int y = bounds.top, row = 0; y < bounds.bottom; y += cellPx, row++) {
                int bottom = Math.min(bounds.bottom, y + cellPx);
                for (int x = bounds.left, col = 0; x < bounds.right; x += cellPx, col++) {
                    int right = Math.min(bounds.right, x + cellPx);
                    Paint paint = ((row + col) & 1) == 0 ? lightPaint : darkPaint;
                    canvas.drawRect(x, y, right, bottom, paint);
                }
            }
            canvas.restoreToCount(save);
        }

        @Override
        public void setAlpha(int alpha) {
            lightPaint.setAlpha(alpha);
            darkPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            lightPaint.setColorFilter(colorFilter);
            darkPaint.setColorFilter(colorFilter);
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}

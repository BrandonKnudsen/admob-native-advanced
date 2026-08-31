package com.capacitorjs.plugins.admobnativeadvanced;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdLoader;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MediaContent;
import com.google.android.gms.ads.MobileAds;
import com.google.android.gms.ads.nativead.MediaView;
import com.google.android.gms.ads.nativead.NativeAd;
import com.google.android.gms.ads.nativead.NativeAdView;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

@CapacitorPlugin(name = "AdMobNativeAdvanced")
public class AdMobNativeAdvancedPlugin extends Plugin {

    private static final String TAG = "AdMobNativeAdvanced";
    private static final long LOAD_TIMEOUT_MS = 10000;

    /** Minimum MediaView size the SDK expects in order to render video creatives. */
    private static final int MIN_MEDIA_DP = 120;

    private volatile boolean isInitialized = false;
    private final Map<String, NativeAd> loadedAds = new ConcurrentHashMap<>();
    private final Map<String, NativeAdView> nativeAdViews = new ConcurrentHashMap<>();
    private final Map<String, Runnable> timeoutTasks = new ConcurrentHashMap<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @PluginMethod
    public void initialize(PluginCall call) {
        try {
            String appId = call.getString("appId");
            if (appId == null || appId.isEmpty()) {
                call.reject("App ID is required");
                return;
            }

            if (isInitialized) {
                call.resolve();
                return;
            }

            Activity activity = getActivity();
            if (activity == null) {
                call.reject("Activity is null");
                return;
            }

            // The SDK reads the application ID from the app's AndroidManifest.xml
            // (com.google.android.gms.ads.APPLICATION_ID); the appId argument is
            // validated here so misconfiguration surfaces early.
            MobileAds.initialize(activity, initializationStatus -> {
                isInitialized = true;
                Log.d(TAG, "AdMob initialized successfully");
                call.resolve();
            });
        } catch (Exception e) {
            Log.e(TAG, "Error initializing AdMob", e);
            call.reject("Failed to initialize AdMob: " + e.getMessage(), e);
        }
    }

    @PluginMethod
    public void loadAd(PluginCall call) {
        if (!isInitialized) {
            call.reject("AdMob must be initialized before loading ads");
            return;
        }

        String adUnitId = call.getString("adUnitId");
        if (adUnitId == null || adUnitId.isEmpty()) {
            call.reject("Missing adUnitId parameter");
            return;
        }

        Activity activity = getActivity();
        if (activity == null) {
            call.reject("Activity is null");
            return;
        }

        // Declared outside the try/catch below so both the callbacks and the
        // failure path can cancel the pending timeout.
        final String requestId = UUID.randomUUID().toString();
        final AtomicBoolean settled = new AtomicBoolean(false);

        // Run on UI thread as required by AdMob
        activity.runOnUiThread(() -> {
            try {
                Runnable timeoutTask = () -> {
                    timeoutTasks.remove(requestId);
                    if (settled.compareAndSet(false, true)) {
                        call.reject("Ad load timeout - no response within " + LOAD_TIMEOUT_MS + "ms");
                    }
                };
                timeoutTasks.put(requestId, timeoutTask);
                mainHandler.postDelayed(timeoutTask, LOAD_TIMEOUT_MS);

                AdLoader adLoader = new AdLoader.Builder(activity, adUnitId)
                    .forNativeAd(nativeAd -> {
                        cancelTimeout(requestId);

                        if (!settled.compareAndSet(false, true)) {
                            // The call was already rejected (timeout); nothing will
                            // ever own this ad, so release it instead of leaking it.
                            Log.w(TAG, "Ad arrived after the call was settled, discarding");
                            nativeAd.destroy();
                            return;
                        }

                        try {
                            String adId = UUID.randomUUID().toString();
                            loadedAds.put(adId, nativeAd);
                            nativeAdViews.put(adId, createNativeAdView(activity, nativeAd));
                            call.resolve(extractAdData(nativeAd, adId));
                        } catch (Exception e) {
                            Log.e(TAG, "Error processing loaded ad", e);
                            nativeAd.destroy();
                            call.reject("Failed to process loaded ad: " + e.getMessage(), e);
                        }
                    })
                    .withAdListener(new AdListener() {
                        @Override
                        public void onAdFailedToLoad(@NonNull LoadAdError loadAdError) {
                            cancelTimeout(requestId);

                            if (!settled.compareAndSet(false, true)) {
                                Log.w(TAG, "Call already settled, ignoring ad load failure");
                                return;
                            }

                            Log.e(TAG, "Ad failed to load: " + loadAdError.getMessage());
                            call.reject(
                                "Failed to load ad: " + loadAdError.getMessage(),
                                String.valueOf(loadAdError.getCode())
                            );
                        }
                    })
                    .build();

                adLoader.loadAd(new AdRequest.Builder().build());
            } catch (Exception e) {
                cancelTimeout(requestId);
                Log.e(TAG, "Error in loadAd UI thread", e);
                if (settled.compareAndSet(false, true)) {
                    call.reject("Failed to load ad: " + e.getMessage(), e);
                }
            }
        });
    }

    @PluginMethod
    public void reportClick(PluginCall call) {
        // Clicks are recorded by the SDK when the user interacts with the
        // NativeAdView; reporting them by hand is neither needed nor permitted.
        JSObject result = new JSObject();
        result.put("message", "Click reporting is handled automatically by the SDK.");
        call.resolve(result);
    }

    @PluginMethod
    public void reportImpression(PluginCall call) {
        // Impressions are recorded by the SDK once the NativeAdView is on
        // screen; reporting them by hand is neither needed nor permitted.
        JSObject result = new JSObject();
        result.put("message", "Impression reporting is handled automatically by the SDK.");
        call.resolve(result);
    }

    @PluginMethod
    public void positionNativeAd(PluginCall call) {
        String adId = call.getString("adId");
        Double x = call.getDouble("x");
        Double y = call.getDouble("y");
        Double width = call.getDouble("width");
        Double height = call.getDouble("height");

        if (adId == null || x == null || y == null || width == null || height == null) {
            call.reject("Invalid parameters or ad not found");
            return;
        }

        NativeAdView adView = nativeAdViews.get(adId);
        if (adView == null) {
            call.reject("Ad not found with ID: " + adId);
            return;
        }

        Activity activity = getActivity();
        if (activity == null) {
            call.reject("Activity is null");
            return;
        }

        activity.runOnUiThread(() -> {
            try {
                // The web layer works in CSS pixels; the view system works in
                // physical pixels, which differ by the display density.
                float density = activity.getResources().getDisplayMetrics().density;
                int left = Math.round((float) (x * density));
                int top = Math.round((float) (y * density));
                int viewWidth = Math.max(Math.round((float) (width * density)), dpToPx(MIN_MEDIA_DP));
                int viewHeight = Math.max(Math.round((float) (height * density)), dpToPx(MIN_MEDIA_DP));

                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(viewWidth, viewHeight);
                params.leftMargin = left;
                params.topMargin = top;
                params.gravity = Gravity.TOP | Gravity.START;
                adView.setLayoutParams(params);

                if (adView.getParent() == null) {
                    ViewGroup content = activity.findViewById(android.R.id.content);
                    if (content == null) {
                        call.reject("Unable to find the activity content view");
                        return;
                    }
                    content.addView(adView);
                }

                adView.setVisibility(View.VISIBLE);
                adView.bringToFront();
                call.resolve();
            } catch (Exception e) {
                Log.e(TAG, "Error positioning native ad", e);
                call.reject("Failed to position native ad: " + e.getMessage(), e);
            }
        });
    }

    @PluginMethod
    public void hideNativeAd(PluginCall call) {
        String adId = call.getString("adId");
        if (adId == null || adId.isEmpty()) {
            call.reject("Ad ID is required");
            return;
        }

        NativeAdView adView = nativeAdViews.get(adId);
        if (adView == null) {
            call.reject("Ad not found with ID: " + adId);
            return;
        }

        Activity activity = getActivity();
        if (activity == null) {
            call.reject("Activity is null");
            return;
        }

        activity.runOnUiThread(() -> {
            detachFromParent(adView);
            call.resolve();
        });
    }

    @PluginMethod
    public void destroyAd(PluginCall call) {
        String adId = call.getString("adId");
        if (adId == null || adId.isEmpty()) {
            call.reject("Ad ID is required");
            return;
        }

        NativeAd nativeAd = loadedAds.remove(adId);
        NativeAdView adView = nativeAdViews.remove(adId);
        if (nativeAd == null && adView == null) {
            call.reject("Ad not found with ID: " + adId);
            return;
        }

        Activity activity = getActivity();
        if (activity == null) {
            releaseAd(nativeAd, adView);
            call.resolve();
            return;
        }

        activity.runOnUiThread(() -> {
            releaseAd(nativeAd, adView);
            call.resolve();
        });
    }

    @PluginMethod
    public void configureNativeAdStyle(PluginCall call) {
        String adId = call.getString("adId");
        JSObject style = call.getObject("style");

        if (adId == null || style == null) {
            call.reject("Invalid parameters or ad not found");
            return;
        }

        NativeAdView adView = nativeAdViews.get(adId);
        if (adView == null) {
            call.reject("Ad not found with ID: " + adId);
            return;
        }

        Activity activity = getActivity();
        if (activity == null) {
            call.reject("Activity is null");
            return;
        }

        activity.runOnUiThread(() -> {
            try {
                applyStyleToNativeAdView(adView, style);
                call.resolve();
            } catch (Exception e) {
                Log.e(TAG, "Error applying native ad style", e);
                call.reject("Failed to configure native ad style: " + e.getMessage(), e);
            }
        });
    }

    @PluginMethod
    public void handleScrollEvent(PluginCall call) {
        // The native overlay does not scroll with the web view, so the web layer
        // repositions it via positionNativeAd; this hook is kept for API parity.
        String adId = call.getString("adId");
        if (adId == null || adId.isEmpty()) {
            call.reject("Ad ID is required");
            return;
        }

        Log.d(TAG, "Scroll event handled for ad: " + adId);
        call.resolve();
    }

    @PluginMethod
    public void setAutoScrollTracking(PluginCall call) {
        // Impressions are tracked by the SDK on Android, so there is no polling
        // timer to enable; kept for API parity with iOS.
        boolean enabled = Boolean.TRUE.equals(call.getBoolean("enabled", false));
        Log.d(TAG, "Auto scroll tracking " + (enabled ? "enabled" : "disabled"));
        call.resolve();
    }

    // MARK: - Native ad view construction

    /**
     * Builds the view hierarchy the Google Mobile Ads SDK requires: every asset
     * lives in a child view registered with the enclosing {@link NativeAdView},
     * which is what lets the SDK measure viewability and record clicks.
     */
    private NativeAdView createNativeAdView(Activity activity, NativeAd nativeAd) {
        NativeAdView adView = new NativeAdView(activity);
        adView.setBackgroundColor(Color.WHITE);

        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dpToPx(12), dpToPx(12), dpToPx(12), dpToPx(12));
        adView.addView(
            container,
            new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        );

        // "Ad" attribution label
        TextView adLabel = new TextView(activity);
        adLabel.setText("Ad");
        adLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        adLabel.setTypeface(null, Typeface.BOLD);
        adLabel.setTextColor(Color.WHITE);
        adLabel.setBackgroundColor(Color.argb(204, 0, 0, 0));
        adLabel.setPadding(dpToPx(4), dpToPx(1), dpToPx(4), dpToPx(1));
        LinearLayout.LayoutParams adLabelParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        adLabelParams.bottomMargin = dpToPx(6);
        container.addView(adLabel, adLabelParams);

        // Icon + headline row
        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView iconView = new ImageView(activity);
        iconView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dpToPx(40), dpToPx(40));
        iconParams.rightMargin = dpToPx(12);
        headerRow.addView(iconView, iconParams);

        TextView headlineView = new TextView(activity);
        headlineView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        headlineView.setTypeface(null, Typeface.BOLD);
        headlineView.setTextColor(Color.parseColor("#333333"));
        headerRow.addView(
            headlineView,
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        );

        container.addView(
            headerRow,
            new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        );

        // Body
        TextView bodyView = new TextView(activity);
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        bodyView.setTextColor(Color.parseColor("#666666"));
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        bodyParams.topMargin = dpToPx(8);
        container.addView(bodyView, bodyParams);

        // Media (images and video creatives are both rendered by the SDK here)
        MediaView mediaView = new MediaView(activity);
        mediaView.setImageScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams mediaParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        );
        mediaParams.topMargin = dpToPx(8);
        mediaParams.height = 0;
        container.addView(mediaView, mediaParams);

        // Store / price / rating row
        LinearLayout appInfoRow = new LinearLayout(activity);
        appInfoRow.setOrientation(LinearLayout.HORIZONTAL);
        appInfoRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView storeView = new TextView(activity);
        storeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        storeView.setTextColor(Color.parseColor("#1976d2"));
        storeView.setPadding(dpToPx(6), dpToPx(2), dpToPx(6), dpToPx(2));
        appInfoRow.addView(storeView);

        TextView priceView = new TextView(activity);
        priceView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        priceView.setTypeface(null, Typeface.BOLD);
        priceView.setTextColor(Color.parseColor("#4caf50"));
        LinearLayout.LayoutParams priceParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        priceParams.leftMargin = dpToPx(8);
        appInfoRow.addView(priceView, priceParams);

        TextView starRatingView = new TextView(activity);
        starRatingView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        starRatingView.setTextColor(Color.parseColor("#ff9800"));
        LinearLayout.LayoutParams ratingParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        ratingParams.leftMargin = dpToPx(8);
        appInfoRow.addView(starRatingView, ratingParams);

        LinearLayout.LayoutParams appInfoParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        appInfoParams.topMargin = dpToPx(8);
        container.addView(appInfoRow, appInfoParams);

        // Call to action
        Button ctaView = new Button(activity);
        ctaView.setAllCaps(false);
        ctaView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        ctaView.setTextColor(Color.WHITE);
        ctaView.setBackground(makeRoundedBackground(Color.parseColor("#2196f3"), dpToPx(4)));
        LinearLayout.LayoutParams ctaParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dpToPx(36)
        );
        ctaParams.topMargin = dpToPx(8);
        container.addView(ctaView, ctaParams);

        // Advertiser
        TextView advertiserView = new TextView(activity);
        advertiserView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        advertiserView.setTextColor(Color.parseColor("#999999"));
        LinearLayout.LayoutParams advertiserParams = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        advertiserParams.topMargin = dpToPx(4);
        container.addView(advertiserView, advertiserParams);

        // Register every asset view with the SDK before handing it the ad.
        adView.setIconView(iconView);
        adView.setHeadlineView(headlineView);
        adView.setBodyView(bodyView);
        adView.setMediaView(mediaView);
        adView.setStoreView(storeView);
        adView.setPriceView(priceView);
        adView.setStarRatingView(starRatingView);
        adView.setCallToActionView(ctaView);
        adView.setAdvertiserView(advertiserView);

        populateNativeAdView(adView, nativeAd);

        // Associating the ad is what starts click and impression tracking.
        adView.setNativeAd(nativeAd);

        return adView;
    }

    private void populateNativeAdView(NativeAdView adView, NativeAd nativeAd) {
        ((TextView) adView.getHeadlineView()).setText(nativeAd.getHeadline());

        setTextOrHide((TextView) adView.getBodyView(), nativeAd.getBody());
        setTextOrHide((TextView) adView.getAdvertiserView(), nativeAd.getAdvertiser());
        setTextOrHide((TextView) adView.getStoreView(), nativeAd.getStore());
        setTextOrHide((TextView) adView.getPriceView(), nativeAd.getPrice());

        TextView starRatingView = (TextView) adView.getStarRatingView();
        Double starRating = nativeAd.getStarRating();
        if (starRating == null) {
            starRatingView.setVisibility(View.GONE);
        } else {
            starRatingView.setText(buildStars(starRating));
            starRatingView.setVisibility(View.VISIBLE);
        }

        View ctaView = adView.getCallToActionView();
        String callToAction = nativeAd.getCallToAction();
        if (callToAction == null) {
            ctaView.setVisibility(View.GONE);
        } else {
            ((Button) ctaView).setText(callToAction);
            ctaView.setVisibility(View.VISIBLE);
        }

        ImageView iconView = (ImageView) adView.getIconView();
        NativeAd.Image icon = nativeAd.getIcon();
        if (icon == null || icon.getDrawable() == null) {
            iconView.setVisibility(View.GONE);
        } else {
            iconView.setImageDrawable(icon.getDrawable());
            iconView.setVisibility(View.VISIBLE);
        }

        MediaView mediaView = adView.getMediaView();
        MediaContent mediaContent = nativeAd.getMediaContent();
        if (mediaView != null) {
            if (mediaContent == null) {
                mediaView.setVisibility(View.GONE);
            } else {
                mediaView.setMediaContent(mediaContent);
                mediaView.setVisibility(View.VISIBLE);
            }
        }
    }

    private void applyStyleToNativeAdView(NativeAdView adView, JSObject style) {
        Integer backgroundColor = parseColor(style.getString("backgroundColor"));
        Double cornerRadius = optDouble(style, "cornerRadius");
        Double borderWidth = optDouble(style, "borderWidth");
        Integer borderColor = parseColor(style.getString("borderColor"));

        if (backgroundColor != null || cornerRadius != null || borderWidth != null || borderColor != null) {
            GradientDrawable background = new GradientDrawable();
            background.setColor(backgroundColor != null ? backgroundColor : Color.WHITE);
            background.setCornerRadius(cornerRadius != null ? dpToPx(cornerRadius.intValue()) : 0);
            if (borderWidth != null && borderWidth > 0) {
                background.setStroke(
                    dpToPx(borderWidth.intValue()),
                    borderColor != null ? borderColor : Color.parseColor("#e0e0e0")
                );
            }
            adView.setBackground(background);
        }

        applyTextStyle(
            (TextView) adView.getHeadlineView(),
            parseColor(style.getString("headlineColor")),
            optDouble(style, "headlineFontSize")
        );
        applyTextStyle(
            (TextView) adView.getBodyView(),
            parseColor(style.getString("bodyColor")),
            optDouble(style, "bodyFontSize")
        );
        applyTextStyle(
            (TextView) adView.getAdvertiserView(),
            parseColor(style.getString("advertiserColor")),
            optDouble(style, "advertiserFontSize")
        );

        Button ctaView = (Button) adView.getCallToActionView();
        if (ctaView != null) {
            Integer ctaBackground = parseColor(style.getString("ctaBackgroundColor"));
            if (ctaBackground != null) {
                ctaView.setBackground(makeRoundedBackground(ctaBackground, dpToPx(4)));
            }
            applyTextStyle(
                ctaView,
                parseColor(style.getString("ctaTextColor")),
                optDouble(style, "ctaFontSize")
            );
        }
    }

    /**
     * Null-safe double lookup. {@link JSObject} inherits org.json's getDouble,
     * which is a checked throw when the key is absent.
     */
    private Double optDouble(JSObject source, String key) {
        if (!source.has(key)) {
            return null;
        }
        double value = source.optDouble(key, Double.NaN);
        return Double.isNaN(value) ? null : value;
    }

    private void applyTextStyle(TextView view, Integer color, Double fontSize) {
        if (view == null) {
            return;
        }
        if (color != null) {
            view.setTextColor(color);
        }
        if (fontSize != null) {
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize.floatValue());
        }
    }

    private void setTextOrHide(TextView view, String text) {
        if (view == null) {
            return;
        }
        if (text == null || text.isEmpty()) {
            view.setVisibility(View.GONE);
        } else {
            view.setText(text);
            view.setVisibility(View.VISIBLE);
        }
    }

    private String buildStars(double rating) {
        int filled = Math.max(0, Math.min(5, (int) rating));
        StringBuilder stars = new StringBuilder();
        for (int i = 0; i < filled; i++) {
            stars.append('★');
        }
        for (int i = filled; i < 5; i++) {
            stars.append('☆');
        }
        return stars.toString();
    }

    private GradientDrawable makeRoundedBackground(int color, int radiusPx) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radiusPx);
        return drawable;
    }

    private Integer parseColor(String hex) {
        if (hex == null || hex.isEmpty()) {
            return null;
        }
        try {
            return Color.parseColor(hex);
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "Ignoring invalid color: " + hex);
            return null;
        }
    }

    private int dpToPx(int dp) {
        Activity activity = getActivity();
        float density = activity != null
            ? activity.getResources().getDisplayMetrics().density
            : 1f;
        return Math.round(dp * density);
    }

    private void detachFromParent(View view) {
        ViewGroup parent = (ViewGroup) view.getParent();
        if (parent != null) {
            parent.removeView(view);
        }
    }

    private void releaseAd(NativeAd nativeAd, NativeAdView adView) {
        if (adView != null) {
            detachFromParent(adView);
            adView.destroy();
        }
        if (nativeAd != null) {
            nativeAd.destroy();
        }
    }

    private void cancelTimeout(String requestId) {
        Runnable timeout = timeoutTasks.remove(requestId);
        if (timeout != null) {
            mainHandler.removeCallbacks(timeout);
        }
    }

    private JSObject extractAdData(NativeAd nativeAd, String adId) {
        JSObject adData = new JSObject();
        adData.put("adId", adId);

        if (nativeAd.getHeadline() != null) {
            adData.put("headline", nativeAd.getHeadline());
        }

        if (nativeAd.getBody() != null) {
            adData.put("body", nativeAd.getBody());
        }

        if (nativeAd.getCallToAction() != null) {
            adData.put("callToAction", nativeAd.getCallToAction());
        }

        if (nativeAd.getAdvertiser() != null) {
            adData.put("advertiser", nativeAd.getAdvertiser());
        }

        if (nativeAd.getStore() != null) {
            adData.put("store", nativeAd.getStore());
        }

        if (nativeAd.getPrice() != null) {
            adData.put("price", nativeAd.getPrice());
        }

        if (nativeAd.getStarRating() != null) {
            adData.put("starRating", nativeAd.getStarRating());
        }

        MediaContent mediaContent = nativeAd.getMediaContent();
        adData.put("hasVideoContent", mediaContent != null && mediaContent.hasVideoContent());

        // The assets below are provided for measuring and laying out the
        // placeholder only. The ad itself is drawn by the SDK inside the
        // NativeAdView, so these must not be used to render the ad in HTML.
        String mediaContentUrl = null;
        if (mediaContent != null && !mediaContent.hasVideoContent()) {
            mediaContentUrl = drawableToBase64(mediaContent.getMainImage());
        }
        adData.put("mediaContentUrl", mediaContentUrl);

        String iconUrl = null;
        if (nativeAd.getIcon() != null) {
            iconUrl = drawableToBase64(nativeAd.getIcon().getDrawable());
        }
        adData.put("iconUrl", iconUrl);

        // AdChoices is rendered by the SDK inside the NativeAdView.
        adData.put("adChoicesIconUrl", null);
        adData.put("adChoicesText", null);

        adData.put("isAppInstallAd", nativeAd.getStore() != null);
        adData.put("isContentAd", nativeAd.getStore() == null);
        adData.put("nativeRendered", true);

        return adData;
    }

    private String drawableToBase64(Drawable drawable) {
        if (!(drawable instanceof BitmapDrawable)) {
            return null;
        }

        Bitmap bitmap = ((BitmapDrawable) drawable).getBitmap();
        if (bitmap == null) {
            return null;
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
    }

    @Override
    protected void handleOnDestroy() {
        super.handleOnDestroy();

        for (Runnable timeoutTask : timeoutTasks.values()) {
            mainHandler.removeCallbacks(timeoutTask);
        }
        timeoutTasks.clear();

        // NativeAd and NativeAdView hold native resources that must be released
        // explicitly; garbage collection alone does not free them.
        List<String> adIds = new ArrayList<>(loadedAds.keySet());
        adIds.addAll(nativeAdViews.keySet());
        for (String adId : adIds) {
            releaseAd(loadedAds.remove(adId), nativeAdViews.remove(adId));
        }
        loadedAds.clear();
        nativeAdViews.clear();
    }
}

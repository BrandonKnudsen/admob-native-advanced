export interface AdMobNativeAdvancedPlugin {
    /**
     * Initialize AdMob with your app ID
     * @param options Configuration options including app ID
     */
    initialize(options: InitializeOptions): Promise<void>;
    /**
     * Load a native advanced ad
     * @param options Ad loading options including ad unit ID
     */
    loadAd(options: LoadAdOptions): Promise<NativeAdData>;
    /**
     * Report ad click to AdMob.
     *
     * @deprecated Both platforms render ads with the Google Mobile Ads SDK's own
     * native ad view, which records clicks itself. This method resolves without
     * doing anything and will be removed in a future release.
     * @param options Options containing the ad ID
     */
    reportClick(options: ReportAdOptions): Promise<void>;
    /**
     * Report ad impression to AdMob.
     *
     * @deprecated Both platforms render ads with the Google Mobile Ads SDK's own
     * native ad view, which records impressions itself. This method resolves
     * without doing anything and will be removed in a future release.
     * @param options Options containing the ad ID
     */
    reportImpression(options: ReportAdOptions): Promise<void>;
    /**
     * Position and show the native ad view over the web view.
     *
     * Coordinates and sizes are CSS pixels, as returned by
     * `getBoundingClientRect()`; the plugin converts them to native units.
     * @param options Positioning and ad ID
     */
    positionNativeAd(options: PositionNativeAdOptions): Promise<void>;
    /**
     * Hide and detach the native ad view. The ad stays loaded and can be
     * positioned again; call `destroyAd` to release it for good.
     * @param options Options containing the ad ID
     */
    hideNativeAd(options: HideNativeAdOptions): Promise<void>;
    /**
     * Configure native ad view styling
     * @param options Styling options for the native ad view
     */
    configureNativeAdStyle(options: ConfigureNativeAdStyleOptions): Promise<void>;
    /**
     * Release a loaded ad and its native view.
     *
     * Native ads hold native resources that are not freed by garbage collection,
     * so every ad returned by `loadAd` should be destroyed once it is no longer
     * on screen — otherwise memory use grows with every ad loaded.
     * @param options Options containing the ad ID
     */
    destroyAd(options: DestroyAdOptions): Promise<void>;
    /**
     * Handle scroll events for native ad synchronization
     * @param options Scroll event options including ad ID
     */
    handleScrollEvent(options: HandleScrollEventOptions): Promise<void>;
    /**
     * Enable or disable automatic scroll tracking for native ads
     * @param options Auto-scroll options
     */
    setAutoScrollTracking(options: AutoScrollTrackingOptions): Promise<void>;
}
export interface InitializeOptions {
    /**
     * Your AdMob app ID (e.g., "ca-app-pub-xxxxxxxxxxxxxxxx~yyyyyyyyyy")
     */
    appId: string;
}
export interface LoadAdOptions {
    /**
     * Your AdMob ad unit ID (e.g., "ca-app-pub-xxxxxxxxxxxxxxxx/yyyyyyyyyy")
     */
    adUnitId: string;
}
export interface PositionNativeAdOptions {
    /**
     * The ID of the ad to position
     */
    adId: string;
    /**
     * Screen X coordinate (CSS pixels)
     */
    x: number;
    /**
     * Screen Y coordinate (CSS pixels)
     */
    y: number;
    /**
     * Width of the ad view (CSS pixels)
     */
    width: number;
    /**
     * Height of the ad view (CSS pixels)
     */
    height: number;
}
export interface HideNativeAdOptions {
    /**
     * The ID of the ad to hide
     */
    adId: string;
}
export interface DestroyAdOptions {
    /**
     * The ID of the ad to release
     */
    adId: string;
}
export interface ReportAdOptions {
    /**
     * The ID of the ad the event relates to
     */
    adId: string;
}
export interface ConfigureNativeAdStyleOptions {
    /**
     * The ID of the ad to style
     */
    adId: string;
    /**
     * Style configuration for the native ad view
     */
    style: NativeAdViewStyle;
}
export interface HandleScrollEventOptions {
    /**
     * The ID of the ad to handle scroll for
     */
    adId: string;
}
export interface AutoScrollTrackingOptions {
    /**
     * Whether to enable automatic scroll tracking
     */
    enabled: boolean;
    /**
     * Optional throttle interval in milliseconds (default: 16ms for 60fps)
     */
    throttleMs?: number;
}
export interface NativeAdViewStyle {
    /**
     * Background color of the ad view (hex format, e.g., '#FFFFFF')
     */
    backgroundColor?: string;
    /**
     * Headline text color (hex format, e.g., '#000000')
     */
    headlineColor?: string;
    /**
     * Body text color (hex format, e.g., '#666666')
     */
    bodyColor?: string;
    /**
     * Advertiser text color (hex format, e.g., '#999999')
     */
    advertiserColor?: string;
    /**
     * Call-to-action button background color (hex format, e.g., '#007AFF')
     */
    ctaBackgroundColor?: string;
    /**
     * Call-to-action button text color (hex format, e.g., '#FFFFFF')
     */
    ctaTextColor?: string;
    /**
     * Corner radius for rounded corners (pixels)
     */
    cornerRadius?: number;
    /**
     * Border width (pixels)
     */
    borderWidth?: number;
    /**
     * Border color (hex format, e.g., '#DDDDDD')
     */
    borderColor?: string;
    /**
     * Headline font size (points)
     */
    headlineFontSize?: number;
    /**
     * Body font size (points)
     */
    bodyFontSize?: number;
    /**
     * Advertiser font size (points)
     */
    advertiserFontSize?: number;
    /**
     * CTA button font size (points)
     */
    ctaFontSize?: number;
}
export interface NativeAdData {
    /**
     * Unique identifier for this ad instance
     */
    adId: string;
    /**
     * Ad headline/title
     */
    headline?: string;
    /**
     * Ad body text/description
     */
    body?: string;
    /**
     * Ad call-to-action text
     */
    callToAction?: string;
    /**
     * Advertiser name
     */
    advertiser?: string;
    /**
     * App store name (for app install ads)
     */
    store?: string;
    /**
     * App price (for app install ads)
     */
    price?: string;
    /**
     * Star rating (for app install ads)
     */
    starRating?: number;
    /**
     * Main ad image URL
     */
    mediaContentUrl?: string;
    /**
     * Ad icon URL
     */
    iconUrl?: string;
    /**
     * AdChoices icon URL
     */
    adChoicesIconUrl?: string;
    /**
     * AdChoices text
     */
    adChoicesText?: string;
    /**
     * Whether this is an app install ad
     */
    isAppInstallAd?: boolean;
    /**
     * Whether this is a content ad
     */
    isContentAd?: boolean;
    /**
     * Whether the ad is rendered by the native SDK. True on iOS and Android;
     * position it with `positionNativeAd` rather than drawing the assets in HTML.
     */
    nativeRendered?: boolean;
}
export interface AdMobError {
    /**
     * Error code
     */
    code: string;
    /**
     * Error message
     */
    message: string;
}

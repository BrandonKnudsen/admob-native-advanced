import type { AdMobNativeAdvancedPlugin, InitializeOptions, LoadAdOptions, NativeAdData, PositionNativeAdOptions, HideNativeAdOptions, DestroyAdOptions, ReportAdOptions, ConfigureNativeAdStyleOptions, HandleScrollEventOptions, AutoScrollTrackingOptions } from './definitions';
export declare class AdMobNativeAdvancedWeb implements AdMobNativeAdvancedPlugin {
    initialize(options: InitializeOptions): Promise<void>;
    loadAd(options: LoadAdOptions): Promise<NativeAdData>;
    reportClick(options: ReportAdOptions): Promise<void>;
    reportImpression(options: ReportAdOptions): Promise<void>;
    positionNativeAd(options: PositionNativeAdOptions): Promise<void>;
    hideNativeAd(options: HideNativeAdOptions): Promise<void>;
    destroyAd(options: DestroyAdOptions): Promise<void>;
    configureNativeAdStyle(options: ConfigureNativeAdStyleOptions): Promise<void>;
    handleScrollEvent(options: HandleScrollEventOptions): Promise<void>;
    setAutoScrollTracking(options: AutoScrollTrackingOptions): Promise<void>;
}

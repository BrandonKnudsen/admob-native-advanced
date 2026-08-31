import Foundation
import Capacitor
import GoogleMobileAds
import UIKit

@objc(AdMobNativeAdvancedPlugin)
public class AdMobNativeAdvancedPlugin: CAPPlugin {

    /// Holds everything belonging to a single in-flight `loadAd` call.
    ///
    /// The `AdLoader` is retained here for the lifetime of the request: the SDK
    /// only keeps a weak reference to it via its delegate, so without a strong
    /// reference the loader would be deallocated before the ad arrives.
    private final class PendingLoad {
        let call: CAPPluginCall
        let adLoader: AdLoader
        var timeout: DispatchWorkItem?

        init(call: CAPPluginCall, adLoader: AdLoader) {
            self.call = call
            self.adLoader = adLoader
        }
    }

    private static let loadTimeout: TimeInterval = 10.0

    private var isInitialized = false
    private var loadedAds: [String: NativeAd] = [:]
    private var nativeAdViews: [String: NativeAdView] = [:]
    private var pendingLoads: [ObjectIdentifier: PendingLoad] = [:]
    private var autoScrollEnabled = false
    private var scrollTimer: Timer?
    private var lastScrollPositions: [String: CGPoint] = [:]
    /// Ads that have already emitted an `adImpression` event, so the visibility
    /// tracker reports each ad at most once instead of on every tick.
    private var reportedImpressions: Set<String> = []

    @objc func initialize(_ call: CAPPluginCall) {
        guard let appId = call.getString("appId"), !appId.isEmpty else {
            call.reject("App ID is required")
            return
        }

        if isInitialized {
            call.resolve()
            return
        }

        // The SDK reads the application ID from the app's Info.plist
        // (GADApplicationIdentifier); the appId argument is validated here so
        // misconfiguration surfaces early.
        MobileAds.shared.start { [weak self] _ in
            DispatchQueue.main.async {
                self?.isInitialized = true
                CAPLog.print("AdMob initialized successfully")
                call.resolve()
            }
        }
    }

    @objc func loadAd(_ call: CAPPluginCall) {
        guard isInitialized else {
            call.reject("AdMob must be initialized before loading ads")
            return
        }

        guard let adUnitId = call.getString("adUnitId"), !adUnitId.isEmpty else {
            call.reject("Missing adUnitId parameter")
            return
        }

        DispatchQueue.main.async { [weak self] in
            guard let self = self else {
                call.reject("Plugin instance deallocated")
                return
            }

            let adLoader = AdLoader(
                adUnitID: adUnitId,
                rootViewController: self.bridge?.viewController,
                adTypes: [.native],
                options: nil
            )
            adLoader.delegate = self

            let key = ObjectIdentifier(adLoader)
            let pending = PendingLoad(call: call, adLoader: adLoader)

            let timeout = DispatchWorkItem { [weak self] in
                guard let self = self, let pending = self.pendingLoads.removeValue(forKey: key) else { return }
                pending.call.reject("Ad load timeout - no response within \(Int(Self.loadTimeout)) seconds")
            }
            pending.timeout = timeout
            self.pendingLoads[key] = pending

            DispatchQueue.main.asyncAfter(deadline: .now() + Self.loadTimeout, execute: timeout)

            adLoader.load(Request())
        }
    }

    @objc func reportClick(_ call: CAPPluginCall) {
        // Clicks are recorded by the SDK when the user interacts with the
        // native ad view; they cannot be reported programmatically.
        call.resolve(["message": "Click reporting is handled automatically by the SDK."])
    }

    @objc func reportImpression(_ call: CAPPluginCall) {
        // Impressions are recorded by the SDK once the ad view is on screen;
        // they cannot be reported programmatically.
        call.resolve(["message": "Impression reporting is handled automatically by the SDK."])
    }

    @objc func positionNativeAd(_ call: CAPPluginCall) {
        guard let adId = call.getString("adId"),
              let nativeAdView = nativeAdViews[adId],
              let x = call.getDouble("x"),
              let y = call.getDouble("y"),
              let width = call.getDouble("width"),
              let height = call.getDouble("height") else {
            call.reject("Invalid parameters or ad not found")
            return
        }

        DispatchQueue.main.async {
            // Ensure minimum dimensions for MediaView (120x120 for video content)
            let minMediaWidth: CGFloat = 120
            let minMediaHeight: CGFloat = 120
            let adjustedWidth = max(width, minMediaWidth)
            let adjustedHeight = max(height, minMediaHeight)

            // Check for overlapping ads before positioning
            let proposedFrame = CGRect(x: x, y: y, width: adjustedWidth, height: adjustedHeight)
            if self.checkForOverlappingAds(proposedFrame: proposedFrame, excludingAdId: adId) {
                call.reject("Ad positioning skipped due to overlap detected")
                return
            }

            // Position the native ad view over the webview
            nativeAdView.frame = proposedFrame

            // Add to the main view controller's view if not already added
            if nativeAdView.superview == nil {
                self.bridge?.viewController?.view.addSubview(nativeAdView)
            }

            // Bring to front to ensure it's visible over webview
            self.bridge?.viewController?.view.bringSubviewToFront(nativeAdView)

            // Store position for scroll tracking
            self.lastScrollPositions[adId] = CGPoint(x: x, y: y)

            call.resolve()
        }
    }

    @objc func hideNativeAd(_ call: CAPPluginCall) {
        guard let adId = call.getString("adId"),
              let nativeAdView = nativeAdViews[adId] else {
            call.reject("Ad not found")
            return
        }

        DispatchQueue.main.async {
            nativeAdView.removeFromSuperview()
            call.resolve()
        }
    }

    @objc func destroyAd(_ call: CAPPluginCall) {
        guard let adId = call.getString("adId"), !adId.isEmpty else {
            call.reject("Ad ID is required")
            return
        }

        DispatchQueue.main.async {
            guard self.loadedAds[adId] != nil || self.nativeAdViews[adId] != nil else {
                call.reject("Ad not found with ID: \(adId)")
                return
            }

            // GADNativeAd keeps the ad view alive through its delegate wiring, so
            // both sides have to be dropped for the ad to actually be released.
            if let adView = self.nativeAdViews.removeValue(forKey: adId) {
                adView.removeFromSuperview()
                adView.nativeAd = nil
            }
            if let nativeAd = self.loadedAds.removeValue(forKey: adId) {
                nativeAd.delegate = nil
            }
            self.lastScrollPositions.removeValue(forKey: adId)
            self.reportedImpressions.remove(adId)

            call.resolve()
        }
    }

    @objc func configureNativeAdStyle(_ call: CAPPluginCall) {
        guard let adId = call.getString("adId"),
              let nativeAdView = nativeAdViews[adId],
              let styleData = call.getObject("style") else {
            call.reject("Invalid parameters or ad not found")
            return
        }

        DispatchQueue.main.async {
            self.applyStyleToNativeAdView(nativeAdView, style: styleData)
            call.resolve()
        }
    }

    @objc func handleScrollEvent(_ call: CAPPluginCall) {
        guard let adId = call.getString("adId") else {
            call.reject("Invalid parameters - adId is required")
            return
        }

        DispatchQueue.main.async {
            // Store that this ad had a scroll event
            self.lastScrollPositions[adId] = CGPoint(x: 0, y: 0) // Simple tracking

            // If auto-scroll is enabled, trigger impression tracking
            if self.autoScrollEnabled {
                self.trackImpression(for: adId)
            }

            call.resolve()
        }
    }

    @objc func setAutoScrollTracking(_ call: CAPPluginCall) {
        let enabled = call.getBool("enabled") ?? false

        DispatchQueue.main.async {
            self.autoScrollEnabled = enabled
            if enabled {
                self.startScrollTracking()
            } else {
                self.stopScrollTracking()
            }
            call.resolve()
        }
    }

    private func startScrollTracking() {
        stopScrollTracking() // Ensure no duplicate timers

        scrollTimer = Timer.scheduledTimer(withTimeInterval: 0.1, repeats: true) { [weak self] _ in
            guard let self = self else { return }

            for adId in self.loadedAds.keys {
                // Each ad is reported at most once, so an ad that stays on
                // screen does not emit an impression on every tick.
                guard !self.reportedImpressions.contains(adId) else { continue }

                if let adView = self.nativeAdViews[adId],
                   adView.superview != nil,
                   let viewController = self.bridge?.viewController {

                    let adViewBounds = adView.convert(adView.bounds, to: viewController.view)
                    if viewController.view.bounds.intersects(adViewBounds) {
                        self.trackImpression(for: adId)
                    }
                }
            }
        }
    }

    private func stopScrollTracking() {
        scrollTimer?.invalidate()
        scrollTimer = nil
    }

    private func trackImpression(for adId: String) {
        guard loadedAds[adId] != nil else { return }
        guard reportedImpressions.insert(adId).inserted else { return }

        notifyListeners("adImpression", data: ["adId": adId])
    }

    private func createNativeAdView(for nativeAd: NativeAd) -> NativeAdView {
        let nativeAdView = NativeAdView(frame: CGRect.zero)

        // Apply container styling to match .native-ad-container
        nativeAdView.backgroundColor = UIColor.white
        nativeAdView.layer.cornerRadius = 8
        nativeAdView.layer.borderWidth = 1
        nativeAdView.layer.borderColor = UIColor(hex: "#e0e0e0")?.cgColor
        nativeAdView.clipsToBounds = true

        // Add subtle shadow to match hover effect
        nativeAdView.layer.shadowColor = UIColor.black.cgColor
        nativeAdView.layer.shadowOffset = CGSize(width: 0, height: 2)
        nativeAdView.layer.shadowRadius = 4
        nativeAdView.layer.shadowOpacity = 0.05
        nativeAdView.layer.masksToBounds = false

        // Create and configure icon view (matches .ad-icon img)
        let iconView = UIImageView()
        iconView.image = nativeAd.icon?.image
        iconView.contentMode = .scaleAspectFill
        iconView.layer.cornerRadius = 4
        iconView.clipsToBounds = true
        nativeAdView.iconView = iconView
        nativeAdView.addSubview(iconView)

        // Create and configure headline label (matches .ad-headline)
        let headlineLabel = UILabel()
        headlineLabel.text = nativeAd.headline
        headlineLabel.font = UIFont.boldSystemFont(ofSize: 16)
        headlineLabel.textColor = UIColor(hex: "#333333")
        headlineLabel.numberOfLines = 0
        headlineLabel.lineBreakMode = .byWordWrapping
        nativeAdView.headlineView = headlineLabel
        nativeAdView.addSubview(headlineLabel)

        // Create and configure body label (matches .ad-body)
        let bodyLabel = UILabel()
        bodyLabel.text = nativeAd.body
        bodyLabel.font = UIFont.systemFont(ofSize: 14)
        bodyLabel.textColor = UIColor(hex: "#666666")
        bodyLabel.numberOfLines = 0
        bodyLabel.lineBreakMode = .byWordWrapping
        nativeAdView.bodyView = bodyLabel
        nativeAdView.addSubview(bodyLabel)

        // Create and configure media view (matches .ad-media img)
        let mediaView = MediaView()
        mediaView.mediaContent = nativeAd.mediaContent
        mediaView.contentMode = .scaleAspectFit
        mediaView.layer.cornerRadius = 4
        mediaView.clipsToBounds = true
        nativeAdView.mediaView = mediaView
        nativeAdView.addSubview(mediaView)

        // Create app info container (matches .ad-app-info)
        let appInfoStack = UIStackView()
        appInfoStack.axis = .horizontal
        appInfoStack.spacing = 8
        appInfoStack.alignment = .center
        nativeAdView.addSubview(appInfoStack)

        // Store info (matches .ad-store)
        if let store = nativeAd.store {
            let storeLabel = UILabel()
            storeLabel.text = store
            storeLabel.font = UIFont.systemFont(ofSize: 12)
            storeLabel.textColor = UIColor(hex: "#1976d2")
            storeLabel.backgroundColor = UIColor(hex: "#e3f2fd")
            storeLabel.layer.cornerRadius = 4
            storeLabel.clipsToBounds = true
            storeLabel.textAlignment = .center
            storeLabel.layoutMargins = UIEdgeInsets(top: 2, left: 6, bottom: 2, right: 6)
            appInfoStack.addArrangedSubview(storeLabel)
        }

        // Price info (matches .ad-price)
        if let price = nativeAd.price {
            let priceLabel = UILabel()
            priceLabel.text = price
            priceLabel.font = UIFont.boldSystemFont(ofSize: 12)
            priceLabel.textColor = UIColor(hex: "#4caf50")
            appInfoStack.addArrangedSubview(priceLabel)
        }

        // Star rating (matches .ad-rating)
        if let starRating = nativeAd.starRating {
            let ratingLabel = UILabel()
            let filled = min(max(Int(starRating.doubleValue), 0), 5)
            ratingLabel.text = String(repeating: "★", count: filled) + String(repeating: "☆", count: 5 - filled)
            ratingLabel.font = UIFont.systemFont(ofSize: 12)
            ratingLabel.textColor = UIColor(hex: "#ff9800")
            appInfoStack.addArrangedSubview(ratingLabel)
        }

        // Create and configure call-to-action button (matches .ad-cta-button)
        let ctaButton = UIButton(type: .system)
        ctaButton.setTitle(nativeAd.callToAction, for: .normal)
        ctaButton.backgroundColor = UIColor(hex: "#2196f3")
        ctaButton.setTitleColor(UIColor.white, for: .normal)
        ctaButton.layer.cornerRadius = 4
        ctaButton.titleLabel?.font = UIFont.systemFont(ofSize: 14)
        ctaButton.isUserInteractionEnabled = false // Let SDK handle full ad clicks
        nativeAdView.callToActionView = ctaButton
        nativeAdView.addSubview(ctaButton)

        // Create and configure advertiser label (matches .ad-advertiser)
        let advertiserLabel = UILabel()
        advertiserLabel.text = nativeAd.advertiser
        advertiserLabel.font = UIFont.systemFont(ofSize: 11)
        advertiserLabel.textColor = UIColor(hex: "#999999")
        nativeAdView.advertiserView = advertiserLabel
        nativeAdView.addSubview(advertiserLabel)

        // Create ad label (matches .ad-label)
        let adLabel = UILabel()
        adLabel.text = "Ad"
        adLabel.font = UIFont.boldSystemFont(ofSize: 11)
        adLabel.textColor = UIColor.white
        adLabel.backgroundColor = UIColor.black.withAlphaComponent(0.8)
        adLabel.layer.cornerRadius = 3
        adLabel.clipsToBounds = true
        adLabel.textAlignment = .center
        nativeAdView.addSubview(adLabel)

        // AdChoices overlay. This must be the SDK's own view so the real
        // AdChoices icon and its tap target are rendered.
        let adChoicesView = AdChoicesView()
        nativeAdView.adChoicesView = adChoicesView
        nativeAdView.addSubview(adChoicesView)

        // Layout subviews programmatically
        setupNativeAdViewLayout(
            nativeAdView,
            appInfoStack: appInfoStack,
            adLabel: adLabel,
            adChoicesView: adChoicesView
        )

        // Associate the native ad (required for tracking)
        nativeAdView.nativeAd = nativeAd

        return nativeAdView
    }

    private func setupNativeAdViewLayout(
        _ nativeAdView: NativeAdView,
        appInfoStack: UIStackView,
        adLabel: UILabel,
        adChoicesView: AdChoicesView
    ) {
        // Disable autoresizing mask translation for all subviews
        nativeAdView.subviews.forEach { $0.translatesAutoresizingMaskIntoConstraints = false }

        guard let headlineView = nativeAdView.headlineView,
              let bodyView = nativeAdView.bodyView,
              let advertiserView = nativeAdView.advertiserView,
              let mediaView = nativeAdView.mediaView,
              let iconView = nativeAdView.iconView,
              let ctaView = nativeAdView.callToActionView else { return }

        NSLayoutConstraint.activate([
            // Container padding: 12px all around (matches SCSS padding)

            // Ad label constraints (absolute top-left, matches .ad-label)
            adLabel.topAnchor.constraint(equalTo: nativeAdView.topAnchor, constant: 8),
            adLabel.leadingAnchor.constraint(equalTo: nativeAdView.leadingAnchor, constant: 8),
            adLabel.widthAnchor.constraint(greaterThanOrEqualToConstant: 24),
            adLabel.heightAnchor.constraint(equalToConstant: 21),

            // AdChoices constraints (absolute top-right, matches .ad-choices)
            adChoicesView.topAnchor.constraint(equalTo: nativeAdView.topAnchor, constant: 8),
            adChoicesView.trailingAnchor.constraint(equalTo: nativeAdView.trailingAnchor, constant: -8),
            adChoicesView.heightAnchor.constraint(equalToConstant: 20),
            adChoicesView.widthAnchor.constraint(equalToConstant: 20),

            // Icon constraints (40x40, float left with margin-right: 12px)
            iconView.leadingAnchor.constraint(equalTo: nativeAdView.leadingAnchor, constant: 12),
            iconView.topAnchor.constraint(equalTo: nativeAdView.topAnchor, constant: 32), // After ad label
            iconView.widthAnchor.constraint(equalToConstant: 40),
            iconView.heightAnchor.constraint(equalToConstant: 40),

            // Headline constraints (next to icon, matches layout)
            headlineView.leadingAnchor.constraint(equalTo: iconView.trailingAnchor, constant: 12),
            headlineView.topAnchor.constraint(equalTo: iconView.topAnchor),
            headlineView.trailingAnchor.constraint(equalTo: nativeAdView.trailingAnchor, constant: -12),

            // Body constraints (full width, below icon/headline)
            bodyView.leadingAnchor.constraint(equalTo: nativeAdView.leadingAnchor, constant: 12),
            bodyView.trailingAnchor.constraint(equalTo: nativeAdView.trailingAnchor, constant: -12),
            bodyView.topAnchor.constraint(equalTo: iconView.bottomAnchor, constant: 8),

            // Media view constraints (full width, below body, ensure minimum 120x120 for video)
            mediaView.leadingAnchor.constraint(equalTo: nativeAdView.leadingAnchor, constant: 12),
            mediaView.trailingAnchor.constraint(equalTo: nativeAdView.trailingAnchor, constant: -12),
            mediaView.topAnchor.constraint(equalTo: bodyView.bottomAnchor, constant: 8),
            mediaView.heightAnchor.constraint(lessThanOrEqualToConstant: 200),
            mediaView.heightAnchor.constraint(greaterThanOrEqualToConstant: 120),
            mediaView.widthAnchor.constraint(greaterThanOrEqualToConstant: 120),

            // App info stack constraints (below media, matches .ad-app-info)
            appInfoStack.leadingAnchor.constraint(equalTo: nativeAdView.leadingAnchor, constant: 12),
            appInfoStack.trailingAnchor.constraint(lessThanOrEqualTo: nativeAdView.trailingAnchor, constant: -12),
            appInfoStack.topAnchor.constraint(equalTo: mediaView.bottomAnchor, constant: 8),
            appInfoStack.heightAnchor.constraint(equalToConstant: 20),

            // CTA button constraints (full width, below app info)
            ctaView.leadingAnchor.constraint(equalTo: nativeAdView.leadingAnchor, constant: 12),
            ctaView.trailingAnchor.constraint(equalTo: nativeAdView.trailingAnchor, constant: -12),
            ctaView.topAnchor.constraint(equalTo: appInfoStack.bottomAnchor, constant: 8),
            ctaView.heightAnchor.constraint(equalToConstant: 36),

            // Advertiser constraints (below CTA, matches .ad-advertiser)
            advertiserView.leadingAnchor.constraint(equalTo: nativeAdView.leadingAnchor, constant: 12),
            advertiserView.trailingAnchor.constraint(equalTo: nativeAdView.trailingAnchor, constant: -12),
            advertiserView.topAnchor.constraint(equalTo: ctaView.bottomAnchor, constant: 4),
            advertiserView.bottomAnchor.constraint(equalTo: nativeAdView.bottomAnchor, constant: -12)
        ])
    }

    private func applyStyleToNativeAdView(_ nativeAdView: NativeAdView, style: [String: Any]) {
        // Container styling
        if let backgroundColor = style["backgroundColor"] as? String {
            nativeAdView.backgroundColor = UIColor(hex: backgroundColor)
        }

        if let cornerRadius = style["cornerRadius"] as? Double {
            nativeAdView.layer.cornerRadius = CGFloat(cornerRadius)
        }

        if let borderWidth = style["borderWidth"] as? Double {
            nativeAdView.layer.borderWidth = CGFloat(borderWidth)
        }

        if let borderColor = style["borderColor"] as? String {
            nativeAdView.layer.borderColor = UIColor(hex: borderColor)?.cgColor
        }

        // Headline styling
        if let headlineLabel = nativeAdView.headlineView as? UILabel {
            if let headlineColor = style["headlineColor"] as? String {
                headlineLabel.textColor = UIColor(hex: headlineColor)
            }
            if let headlineFontSize = style["headlineFontSize"] as? Double {
                headlineLabel.font = UIFont.boldSystemFont(ofSize: CGFloat(headlineFontSize))
            }
        }

        // Body styling
        if let bodyLabel = nativeAdView.bodyView as? UILabel {
            if let bodyColor = style["bodyColor"] as? String {
                bodyLabel.textColor = UIColor(hex: bodyColor)
            }
            if let bodyFontSize = style["bodyFontSize"] as? Double {
                bodyLabel.font = UIFont.systemFont(ofSize: CGFloat(bodyFontSize))
            }
        }

        // Advertiser styling
        if let advertiserLabel = nativeAdView.advertiserView as? UILabel {
            if let advertiserColor = style["advertiserColor"] as? String {
                advertiserLabel.textColor = UIColor(hex: advertiserColor)
            }
            if let advertiserFontSize = style["advertiserFontSize"] as? Double {
                advertiserLabel.font = UIFont.systemFont(ofSize: CGFloat(advertiserFontSize))
            }
        }

        // CTA button styling
        if let ctaButton = nativeAdView.callToActionView as? UIButton {
            if let ctaBackgroundColor = style["ctaBackgroundColor"] as? String {
                ctaButton.backgroundColor = UIColor(hex: ctaBackgroundColor)
            }
            if let ctaTextColor = style["ctaTextColor"] as? String {
                ctaButton.setTitleColor(UIColor(hex: ctaTextColor), for: .normal)
            }
            if let ctaFontSize = style["ctaFontSize"] as? Double {
                ctaButton.titleLabel?.font = UIFont.systemFont(ofSize: CGFloat(ctaFontSize))
            }
        }

        // Apply hover-like shadow effect
        nativeAdView.layer.shadowOpacity = 0.1
    }

    private func extractAdData(from nativeAd: NativeAd, adId: String) -> [String: Any] {
        var adData: [String: Any] = [:]
        adData["adId"] = adId
        if let headline = nativeAd.headline { adData["headline"] = headline }
        if let body = nativeAd.body { adData["body"] = body }
        if let callToAction = nativeAd.callToAction { adData["callToAction"] = callToAction }
        if let advertiser = nativeAd.advertiser { adData["advertiser"] = advertiser }
        if let store = nativeAd.store { adData["store"] = store }
        if let price = nativeAd.price { adData["price"] = price }
        if let starRating = nativeAd.starRating { adData["starRating"] = starRating.doubleValue }

        // Media content: check for video content, otherwise get images
        adData["hasVideoContent"] = nativeAd.mediaContent.hasVideoContent

        // Get main image from images array
        if let mainImage = nativeAd.images?.first?.image {
            adData["mediaContentUrl"] = imageToBase64(mainImage)
        }

        // Icon
        if let iconImage = nativeAd.icon?.image {
            adData["iconUrl"] = imageToBase64(iconImage)
        }

        // AdChoices is rendered by the SDK inside the native ad view, so there
        // is no asset to hand to the WebView.
        adData["adChoicesIconUrl"] = nil
        adData["adChoicesText"] = nil

        // Determine ad type
        adData["isAppInstallAd"] = nativeAd.store != nil
        adData["isContentAd"] = nativeAd.store == nil

        // Mark as natively rendered for iOS
        adData["nativeRendered"] = true

        return adData
    }

    private func imageToBase64(_ image: UIImage) -> String? {
        guard let data = image.pngData() else { return nil }
        return "data:image/png;base64," + data.base64EncodedString()
    }

    /// Removes the pending call for `adLoader` and cancels its timeout.
    private func takePendingLoad(for adLoader: AdLoader) -> PendingLoad? {
        guard let pending = pendingLoads.removeValue(forKey: ObjectIdentifier(adLoader)) else {
            return nil
        }
        pending.timeout?.cancel()
        pending.timeout = nil
        return pending
    }

    private func checkForOverlappingAds(proposedFrame: CGRect, excludingAdId: String) -> Bool {
        for (adId, adView) in nativeAdViews {
            if adId != excludingAdId && adView.superview != nil {
                if proposedFrame.intersects(adView.frame) {
                    // Check if intersection is significant (more than 20x20 pixels)
                    let intersection = proposedFrame.intersection(adView.frame)
                    if intersection.width > 20 && intersection.height > 20 {
                        return true
                    }
                }
            }
        }
        return false
    }

    /// Looks up the identifier a native ad was stored under.
    private func adId(for nativeAd: NativeAd) -> String? {
        return loadedAds.first(where: { $0.value === nativeAd })?.key
    }

    deinit {
        scrollTimer?.invalidate()
        scrollTimer = nil
        lastScrollPositions.removeAll()

        for (_, adView) in nativeAdViews {
            adView.removeFromSuperview()
        }
        nativeAdViews.removeAll()
        loadedAds.removeAll()

        for (_, pending) in pendingLoads {
            pending.timeout?.cancel()
        }
        pendingLoads.removeAll()
    }
}

// MARK: - NativeAdLoaderDelegate
extension AdMobNativeAdvancedPlugin: NativeAdLoaderDelegate {
    @MainActor
    public func adLoader(_ adLoader: AdLoader, didReceive nativeAd: NativeAd) {
        // Take the pending call (this also cancels its timeout)
        guard let pending = takePendingLoad(for: adLoader) else {
            CAPLog.print("Warning: Received ad but no pending call found")
            return
        }

        // Generate unique ad ID and store the ad
        let adId = UUID().uuidString
        loadedAds[adId] = nativeAd

        // Set delegate for click/impression handling
        nativeAd.delegate = self

        // Create native ad view for iOS overlay
        nativeAdViews[adId] = createNativeAdView(for: nativeAd)

        // Extract ad data and resolve the call
        pending.call.resolve(extractAdData(from: nativeAd, adId: adId))
    }

    @MainActor
    public func adLoader(_ adLoader: AdLoader, didFailToReceiveAdWithError error: Error) {
        CAPLog.print("Ad failed to load: \(error.localizedDescription)")

        guard let pending = takePendingLoad(for: adLoader) else {
            CAPLog.print("Warning: Ad load failed but no pending call found")
            return
        }

        pending.call.reject("Failed to load ad: \(error.localizedDescription)")
    }
}

// MARK: - NativeAdDelegate
extension AdMobNativeAdvancedPlugin: NativeAdDelegate {
    @MainActor
    public func nativeAdDidRecordClick(_ nativeAd: NativeAd) {
        guard let adId = adId(for: nativeAd) else { return }
        notifyListeners("adClicked", data: ["adId": adId])
    }

    @MainActor
    public func nativeAdDidRecordImpression(_ nativeAd: NativeAd) {
        guard let adId = adId(for: nativeAd) else { return }
        trackImpression(for: adId)
    }

    @MainActor
    public func nativeAdWillPresentScreen(_ nativeAd: NativeAd) {
        guard let adId = adId(for: nativeAd) else { return }
        notifyListeners("adWillPresentScreen", data: ["adId": adId])
    }

    @MainActor
    public func nativeAdDidDismissScreen(_ nativeAd: NativeAd) {
        guard let adId = adId(for: nativeAd) else { return }
        notifyListeners("adDidDismissScreen", data: ["adId": adId])
    }
}

// MARK: - UIColor Extension for Hex Colors
extension UIColor {
    convenience init?(hex: String) {
        guard hex.hasPrefix("#") else { return nil }

        let hexColor = String(hex.dropFirst())
        guard hexColor.count == 6 else { return nil }

        var hexNumber: UInt64 = 0
        guard Scanner(string: hexColor).scanHexInt64(&hexNumber) else { return nil }

        self.init(
            red: CGFloat((hexNumber & 0xff0000) >> 16) / 255,
            green: CGFloat((hexNumber & 0x00ff00) >> 8) / 255,
            blue: CGFloat(hexNumber & 0x0000ff) / 255,
            alpha: 1.0
        )
    }
}

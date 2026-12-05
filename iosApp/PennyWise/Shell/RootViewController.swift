import PennyWiseKit
import UIKit

/// Hosts the shared Compose UI full-screen and overlays the native chrome on it:
/// a standalone `UITabBar` with the four root tabs, the Ask button and the
/// tab's docked action. The bar is a sibling view, not a `UITabBarController`,
/// so navigation stays in Compose (one back stack per tab, Navigation 3) and
/// Swift only draws what `NavChromeBridge` publishes.
@MainActor
final class RootViewController: UIViewController {
    private let chrome = NavChromeBridge()
    private lazy var composeController = MainViewControllerKt.MainViewController(chrome: chrome)
    private let overlay = ChromeOverlayView()
    private let tabBar = UITabBar()
    private let askButton = UIButton(type: .system)
    private let actionButton = UIButton(type: .system)
    /// Where Ask sits at the trailing end of the bar; the docked action stacks
    /// above it, or takes it when Ask is hidden.
    private let askSlot = UILayoutGuide()
    private var actionAboveAsk: [NSLayoutConstraint] = []
    private var actionInAskSlot: [NSLayoutConstraint] = []
    private var subscription: (any Cancellable)?
    private var current: NavChromeState?
    private var reportedInset: Float = -1

    private static let tabs: [(title: String, symbol: String)] = [
        ("Home", "house.fill"),
        ("Transactions", "list.bullet.rectangle"),
        ("Plan", "banknote"),
        ("Insights", "chart.bar.xaxis"),
    ]

    isolated deinit {
        subscription?.cancel()
    }

    override func viewDidLoad() {
        super.viewDidLoad()

        addChild(composeController)
        composeController.view.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(composeController.view)
        pin(composeController.view, to: view)
        composeController.didMove(toParent: self)

        // Added once, above the Compose view, and never moved again: Compose
        // Multiplatform adds its sheet and dialog layers to the root view later,
        // above this, so they cover the bar (docs/spikes/s1-ios-shell.md).
        overlay.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(overlay)
        pin(overlay, to: view)

        setUpTabBar()
        setUpButtons()

        subscription = chrome.observe { [weak self] state in
            // NavChromeBridge delivers on the main thread.
            MainActor.assumeIsolated { self?.apply(state) }
        }
    }

    override var preferredStatusBarStyle: UIStatusBarStyle {
        guard let current else { return .default }
        return current.isDark ? .lightContent : .darkContent
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        reportInset()
    }

    // MARK: - Layout

    private func setUpTabBar() {
        tabBar.translatesAutoresizingMaskIntoConstraints = false
        tabBar.delegate = self
        tabBar.items = Self.tabs.enumerated().map { index, tab in
            UITabBarItem(title: tab.title, image: UIImage(systemName: tab.symbol), tag: index)
        }
        tabBar.selectedItem = tabBar.items?.first
        overlay.addSubview(tabBar)
        overlay.passthroughBackgrounds = [tabBar]
    }

    private func setUpButtons() {
        overlay.addLayoutGuide(askSlot)
        for button in [askButton, actionButton] {
            button.translatesAutoresizingMaskIntoConstraints = false
            button.showsLargeContentViewer = true
            button.addInteraction(UILargeContentViewerInteraction())
            overlay.addSubview(button)
        }
        askButton.accessibilityLabel = "Ask"
        askButton.largeContentTitle = "Ask"
        askButton.addTarget(self, action: #selector(askTapped), for: .touchUpInside)
        actionButton.addTarget(self, action: #selector(actionTapped), for: .touchUpInside)

        let guide = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            askSlot.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -16),
            askSlot.widthAnchor.constraint(equalToConstant: 56),
            askSlot.heightAnchor.constraint(equalToConstant: 56),
            askSlot.centerYAnchor.constraint(equalTo: tabBar.topAnchor, constant: 32),

            askButton.centerXAnchor.constraint(equalTo: askSlot.centerXAnchor),
            askButton.centerYAnchor.constraint(equalTo: askSlot.centerYAnchor),
            askButton.widthAnchor.constraint(equalTo: askSlot.widthAnchor),
            askButton.heightAnchor.constraint(equalTo: askSlot.heightAnchor),

            tabBar.leadingAnchor.constraint(equalTo: guide.leadingAnchor),
            tabBar.trailingAnchor.constraint(equalTo: askSlot.leadingAnchor, constant: -4),
            tabBar.bottomAnchor.constraint(equalTo: view.bottomAnchor),

            actionButton.centerXAnchor.constraint(equalTo: askSlot.centerXAnchor),
            actionButton.widthAnchor.constraint(equalToConstant: 48),
            actionButton.heightAnchor.constraint(equalToConstant: 48),
        ])
        actionAboveAsk = [actionButton.bottomAnchor.constraint(equalTo: askSlot.topAnchor, constant: -12)]
        actionInAskSlot = [actionButton.centerYAnchor.constraint(equalTo: askSlot.centerYAnchor)]
        NSLayoutConstraint.activate(actionAboveAsk)
    }

    private func pin(_ child: UIView, to parent: UIView) {
        NSLayoutConstraint.activate([
            child.leadingAnchor.constraint(equalTo: parent.leadingAnchor),
            child.trailingAnchor.constraint(equalTo: parent.trailingAnchor),
            child.topAnchor.constraint(equalTo: parent.topAnchor),
            child.bottomAnchor.constraint(equalTo: parent.bottomAnchor),
        ])
    }

    /// Tells Compose how much of the bottom the bar covers (bar plus safe area),
    /// so its scrollables can pad their last rows above it.
    private func reportInset() {
        let inset = tabBar.isHidden ? 0 : Float(view.bounds.maxY - tabBar.frame.minY)
        guard inset != reportedInset else { return }
        reportedInset = inset
        chrome.setBottomBarInset(points: inset)
    }

    // MARK: - State from Kotlin

    private func apply(_ state: NavChromeState) {
        let previous = current
        current = state

        let primary = UIColor(argb: state.primaryArgb)
        overlay.tintColor = primary
        // Only the native chrome and the status bar take the app's own style. The
        // Compose child keeps the system's traits: its isSystemInDarkTheme() reads
        // them, so overriding the root would pin the System theme to the last
        // explicit choice.
        let style: UIUserInterfaceStyle = state.isDark ? .dark : .light
        if overlay.overrideUserInterfaceStyle != style {
            overlay.overrideUserInterfaceStyle = style
            setNeedsStatusBarAppearanceUpdate()
        }
        // The root view too: the bar's constraints mix its guide with the overlay's
        // views, and leading/trailing must resolve the same way on both.
        let direction = UISemanticContentAttribute(isRtl: state.isRtl)
        if view.semanticContentAttribute != direction {
            for view in [view!, overlay, tabBar, askButton, actionButton] {
                view.semanticContentAttribute = direction
            }
            view.setNeedsLayout()
        }

        let barVisible = state.tabIndex >= 0
        // A Compose sheet or dialog is modal: keep VoiceOver out of the bar behind it.
        overlay.accessibilityElementsHidden = state.modalVisible
        tabBar.isHidden = !barVisible
        let askShown = barVisible && state.askVisible
        askButton.isHidden = !askShown
        actionButton.isHidden = !barVisible || state.dockedAction == nil
        if askShown != (previous.map { $0.tabIndex >= 0 && $0.askVisible } ?? true) {
            NSLayoutConstraint.deactivate(askShown ? actionInAskSlot : actionAboveAsk)
            NSLayoutConstraint.activate(askShown ? actionAboveAsk : actionInAskSlot)
        }

        if state.askSelected {
            tabBar.selectedItem = nil
        } else if let items = tabBar.items, items.indices.contains(Int(state.tabIndex)) {
            tabBar.selectedItem = items[Int(state.tabIndex)]
        }

        if previous?.askSelected != state.askSelected || previous?.primaryArgb != state.primaryArgb {
            askButton.configuration = ChromeButtonStyle.ask(selected: state.askSelected, tint: primary)
            askButton.accessibilityTraits = state.askSelected ? [.button, .selected] : .button
        }
        if let action = state.dockedAction {
            actionButton.configuration = ChromeButtonStyle.dockedAction(symbol: action.iconName, tint: primary)
            actionButton.accessibilityLabel = action.accessibilityLabel
            actionButton.largeContentTitle = action.accessibilityLabel
        }

        view.setNeedsLayout()
        reportInset()
    }

    @objc private func askTapped() {
        chrome.onAsk()
    }

    @objc private func actionTapped() {
        chrome.onDockedAction()
    }
}

extension RootViewController: UITabBarDelegate {
    func tabBar(_ tabBar: UITabBar, didSelect item: UITabBarItem) {
        chrome.selectTab(index: Int32(item.tag))
    }
}

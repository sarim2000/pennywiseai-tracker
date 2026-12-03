# PennyWise iOS extensions

The iOS project embeds a WidgetKit extension and a Share extension. Both declare the App Group `group.com.pennywiseai.iosApp` alongside the main app. The widget target also declares `NSFileProtectionComplete`, which makes WidgetKit hide financial content when the device is locked. The main app owns the ledger in its existing sandbox. [Apple App Groups](https://developer.apple.com/documentation/Xcode/configuring-app-groups) · [Apple widget privacy](https://developer.apple.com/documentation/widgetkit/creating-a-widget-extension)

## Device signing

The signing team needs to register the App Group and attach it to `com.pennywiseai.iosApp`, `com.pennywiseai.iosApp.PennyWiseWidgets`, and `com.pennywiseai.iosApp.PennyWiseShare`. Enable complete Data Protection on the widget identifier and regenerate the three provisioning profiles. The app and extension versions must match in the archive. The Release lane allows Xcode to update provisioning when the signed-in account has permission. A simulator build with signing disabled verifies packaging and compilation. Verify the capabilities separately with a signed archive and physical device.

## Widgets and Control Center

In **Settings → Privacy & Security**, turn on **Show Financial Details in Widgets** and add a widget from the Home Screen. Budgets, recent activity, monthly spending by currency, goals, bills and the active spending challenge each display a short summary. The app replaces its protected snapshot after changes while active. Monthly spending and budget sections expire at their period boundaries. The challenge snapshot expires at the start of the next day. Every section expires after 36 hours at most. Turning off widget details, hiding amounts or enabling App Lock removes the snapshot and requests a timeline refresh from WidgetKit. The system decides when to redraw a timeline. [Apple timeline refresh](https://developer.apple.com/documentation/widgetkit/keeping-a-widget-up-to-date)

On iOS 18 or newer, add **PennyWise Quick Add** in Control Center and verify it opens the transaction form. Quick Add is also available from the widget gallery on supported iOS 16 Home and Lock Screens. Both entry points use the main app’s unlock flow when App Lock is enabled.

**Budget Alerts** shows a generic in-app notice at 80% and again at the limit for active spending budgets in the current cycle. PennyWise remembers the highest threshold shown for each budget and cycle.

## Shared imports

Share one text message, PDF, CSV, XLSX or photo from an app that exposes the item. In **PennyWise**, tap **Save for Review**, open the main app, then tap **Review shared imports**. Text goes to the bank message preview. Statements reuse the existing file import preview. A shared image is read by on-device Vision and can fill an editable transaction draft. Review the recognized text, currency and amount before saving in the main app.

The inbox holds up to eight items with a combined limit of 36 MiB. Each file or photo can use up to 12 MiB, and a text item up to 16 KiB. Pending items are protected with `NSFileProtectionComplete` and excluded from backups. Saving or discarding clears the item. Items older than seven days are removed on the next inbox access.

On a signed iPhone, confirm the widget details update after a change, hide under device lock, and disappear after turning off the widget preference, hiding amounts or enabling App Lock. Test Quick Add with App Lock enabled and verify Share intake from Files and Photos. Source apps determine whether their text can be shared. When the source only supports copying, paste the text in PennyWise.

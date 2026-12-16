const rawBrandName = process.env.BRAND_NAME?.trim() || "Autocent";
const brandSlug = rawBrandName.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "") || "autocent";

/**
 * Centralized brand and upstream-attribution strings for the relay.
 * Override BRAND_NAME via environment variable to rebrand without code edits.
 */
export const BRAND = {
	appName: rawBrandName,
	appSlug: brandSlug,
	aiTileName: `${rawBrandName} AI`,
	relayTitle: `${rawBrandName} AI relay`,
	dashboardClient: `${rawBrandName} dashboard`,
	dashboardTitle: `${rawBrandName} Dashboard`,
	userAgent: `${brandSlug}-relay/1.0`,
	submitHeader: "X-Autocent-Submit",
	legacySubmitHeader: "X-PennyWise-Submit",
	upstreamName: "PennyWise",
	upstreamUrl: "https://pennywise.zynth.dev",
	attributionNote: `${rawBrandName} cannot be possible without its base, PennyWise.`,
	attributionCta: "Visit PennyWise",
} as const;

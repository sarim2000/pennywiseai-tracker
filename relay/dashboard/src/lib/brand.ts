const appName = import.meta.env.VITE_BRAND_NAME?.trim() || "Autocent";
const appSlug = appName.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "") || "autocent";

/**
 * Centralized brand and upstream-attribution strings for the web dashboard.
 */
export const BRAND = {
	appName,
	appSlug,
	dashboardClient: `${appName} dashboard`,
	dashboardTitle: `${appName} Dashboard`,
	upstreamName: "PennyWise",
	upstreamUrl: "https://pennywise.zynth.dev",
	attributionNote: `${appName} cannot be possible without its base, PennyWise.`,
	attributionCta: "Visit PennyWise",
} as const;

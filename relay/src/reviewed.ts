import { textResult, type ToolResult } from "./tools";

export type ReviewedVersion = 2 | 3 | 4;
export const REVIEWED_HEADER = "X-PennyWise-Reviewed-Writes";
export const PROPOSE_CATEGORY = "propose_create_category";
export const PROPOSE_ALIASES = "propose_set_merchant_aliases";
export const PROPOSE_TRANSACTIONS = "propose_update_transactions";
export const CHANGE_STATUS = "get_change_status";

const uuidPattern = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const grantPattern = /^[0-9a-f]{32}$/;
const statusValues = ["pending_confirmation", "applied", "unchanged", "refused", "cancelled", "expired", "stale"] as const;

export type ReviewStatus = typeof statusValues[number];
export type CategoryArguments = { name: string; is_income?: boolean };
export type MerchantAliasArguments = { aliases: { merchant: string; alias: string }[] };
type TransactionEdit = { id: string; category?: string; tags?: string[]; excluded_from_analytics?: boolean };
export type ReviewedProposal =
	| { idempotencyKey: string; name: "create_category"; arguments: CategoryArguments }
	| { idempotencyKey: string; name: "set_merchant_aliases"; arguments: MerchantAliasArguments }
	| { idempotencyKey: string; name: "update_transactions"; arguments: { updates: TransactionEdit[] } };

const REVIEWED_TOOLS = [
	{
		name: PROPOSE_CATEGORY,
		title: "Propose a category for iPhone review",
		description: "Ask the user to review a new category in PennyWise on their iPhone. The reply is a proposal status, and only the user's approval on the phone can create the category. Keep the idempotency key for retries.",
		inputSchema: {
			type: "object",
			properties: {
				name: { type: "string", minLength: 1, maxLength: 100 },
				is_income: { type: "boolean", default: false },
				idempotency_key: { type: "string", format: "uuid", description: "Use the same UUID when retrying this proposal." },
			},
			required: ["name", "idempotency_key"],
			additionalProperties: false,
		},
		annotations: { readOnlyHint: false, destructiveHint: false, idempotentHint: true, openWorldHint: false },
	},
	{
		name: PROPOSE_ALIASES,
		title: "Propose merchant aliases for iPhone review",
		description: "Ask the user to review up to 20 merchant display names in PennyWise. A literal empty alias clears it. Only the user's approval on the phone can apply the changes. Keep the idempotency key for retries.",
		inputSchema: {
			type: "object",
			properties: {
				aliases: {
					type: "array", minItems: 1, maxItems: 20,
					items: {
						type: "object",
						properties: {
							merchant: { type: "string", minLength: 1, maxLength: 100 },
							alias: { type: "string", maxLength: 100 },
						},
						required: ["merchant", "alias"],
						additionalProperties: false,
					},
				},
				idempotency_key: { type: "string", format: "uuid", description: "Use the same UUID when retrying this proposal." },
			},
			required: ["aliases", "idempotency_key"],
			additionalProperties: false,
		},
		annotations: { readOnlyHint: false, destructiveHint: false, idempotentHint: true, openWorldHint: false },
	},
	{
		name: PROPOSE_TRANSACTIONS,
		title: "Propose transaction edits for iPhone review",
		description: "Ask the user to review category, tags or analytics visibility for existing transaction IDs from search_transactions. A tags list replaces all tags; [] clears them. The phone applies the batch after local approval. Keep the same idempotency key for retries.",
		inputSchema: {
			type: "object",
			properties: {
				updates: {
					type: "array", minItems: 1, maxItems: 100,
					items: {
						type: "object",
						properties: {
							id: { type: "string", pattern: "^[1-9][0-9]{0,18}$" },
							category: { type: "string", minLength: 1, maxLength: 100 },
							tags: { type: "array", maxItems: 10, items: { type: "string", minLength: 1, maxLength: 40 } },
							excluded_from_analytics: { type: "boolean" },
						},
						required: ["id"],
						anyOf: [{ required: ["category"] }, { required: ["tags"] }, { required: ["excluded_from_analytics"] }],
						additionalProperties: false,
					},
				},
				idempotency_key: { type: "string", format: "uuid" },
			},
			required: ["updates", "idempotency_key"],
			additionalProperties: false,
		},
		annotations: { readOnlyHint: false, destructiveHint: false, idempotentHint: true, openWorldHint: false },
	},
	{
		name: CHANGE_STATUS,
		title: "Read reviewed change status",
		description: "Read the status of an iPhone proposal using its operation ID. This tool cannot approve or apply the change.",
		inputSchema: {
			type: "object",
			properties: { operation_id: { type: "string", format: "uuid" } },
			required: ["operation_id"],
			additionalProperties: false,
		},
		annotations: { readOnlyHint: true, destructiveHint: false, idempotentHint: true, openWorldHint: false },
	},
] as const;

export function isReviewedVersion(value: unknown): value is ReviewedVersion {
	return value === 2 || value === 3 || value === 4;
}

export function requestedReviewedVersion(value: string | null): ReviewedVersion | null {
	const version = Number(value);
	return isReviewedVersion(version) && String(version) === value ? version : null;
}

export function reviewedTools(version: ReviewedVersion) {
	return REVIEWED_TOOLS.filter(({ name }) =>
		(name !== PROPOSE_ALIASES || version >= 3) && (name !== PROPOSE_TRANSACTIONS || version >= 4));
}

export function supportsReviewedProposal(version: ReviewedVersion, proposal: ReviewedProposal): boolean {
	return proposal.name === "create_category" ||
		(proposal.name === "set_merchant_aliases" && version >= 3) ||
		(proposal.name === "update_transactions" && version >= 4);
}

export function reviewedEnabled(env: Env): boolean {
	return (env as Env & { PENNYWISE_REVIEWED_WRITES?: string }).PENNYWISE_REVIEWED_WRITES === "YES";
}

export function record(value: unknown): Record<string, unknown> | null {
	return value !== null && typeof value === "object" && !Array.isArray(value) ? value as Record<string, unknown> : null;
}

export function uuid(value: unknown): string | null {
	return typeof value === "string" && uuidPattern.test(value) ? value.toLowerCase() : null;
}

export function verifiedBinding(value: unknown): value is string {
	return typeof value === "string" && grantPattern.test(value);
}

export function reviewStatus(value: unknown): value is ReviewStatus {
	return (statusValues as readonly unknown[]).includes(value);
}

export function categoryProposal(raw: unknown): ReviewedProposal | null {
	const value = record(raw);
	if (!value || Object.keys(value).some((key) => !["name", "is_income", "idempotency_key"].includes(key))) return null;
	const { name, is_income } = value;
	const idempotencyKey = uuid(value.idempotency_key);
	if (!idempotencyKey || typeof name !== "string" || name.length > 100 || !name.trim() ||
		/[\u0000-\u001f\u007f-\u009f]/.test(name) || (is_income !== undefined && typeof is_income !== "boolean")) return null;
	return { idempotencyKey, name: "create_category", arguments: { name, ...(is_income === undefined ? {} : { is_income }) } };
}

export function merchantAliasProposal(raw: unknown): ReviewedProposal | null {
	const value = record(raw);
	if (!value || Object.keys(value).some((key) => !["aliases", "idempotency_key"].includes(key))) return null;
	const idempotencyKey = uuid(value.idempotency_key);
	if (!idempotencyKey || !Array.isArray(value.aliases) || value.aliases.length < 1 || value.aliases.length > 20) return null;
	const aliases: MerchantAliasArguments["aliases"] = [];
	for (const rawRow of value.aliases) {
		const row = record(rawRow);
		if (!row || Object.keys(row).some((key) => key !== "merchant" && key !== "alias")) return null;
		const { merchant, alias } = row;
		if (!aliasText(merchant, false) || !aliasText(alias, true)) return null;
		aliases.push({ merchant, alias });
	}
	return { idempotencyKey, name: "set_merchant_aliases", arguments: { aliases } };
}

export function transactionEditProposal(raw: unknown): ReviewedProposal | null {
	const value = record(raw);
	if (!value || Object.keys(value).some((key) => key !== "updates" && key !== "idempotency_key")) return null;
	const idempotencyKey = uuid(value.idempotency_key);
	if (!idempotencyKey || !Array.isArray(value.updates) || !value.updates.length || value.updates.length > 100) return null;
	const updates: TransactionEdit[] = [];
	const ids = new Set<string>();
	for (const input of value.updates) {
		const row = record(input);
		if (!row || Object.keys(row).some((key) => !["id", "category", "tags", "excluded_from_analytics"].includes(key))) return null;
		const { id, category, tags, excluded_from_analytics } = row;
		if (typeof id !== "string" || !/^[1-9][0-9]{0,18}$/.test(id) || BigInt(id) > 9223372036854775807n || ids.has(id)) return null;
		const edit: TransactionEdit = { id };
		if ("category" in row) {
			if (!aliasText(category, false)) return null;
			edit.category = category;
		}
		if ("tags" in row) {
			if (!Array.isArray(tags) || tags.length > 10 || tags.some((tag) =>
				!aliasText(tag, false) || tag.length > 40)) return null;
			edit.tags = tags;
		}
		if ("excluded_from_analytics" in row) {
			if (typeof excluded_from_analytics !== "boolean") return null;
			edit.excluded_from_analytics = excluded_from_analytics;
		}
		if (Object.keys(edit).length < 2) return null;
		ids.add(id);
		updates.push(edit);
	}
	return { idempotencyKey, name: "update_transactions", arguments: { updates } };
}

function aliasText(value: unknown, allowEmpty: boolean): value is string {
	return typeof value === "string" && value.length <= 100 &&
		((allowEmpty && value === "") || value.trim().length > 0) && !/[\u0000-\u001f\u007f-\u009f\uD800-\uDFFF]/u.test(value);
}

export function statusOperation(raw: unknown): string | null {
	const value = record(raw);
	return value && Object.keys(value).length === 1 ? uuid(value.operation_id) : null;
}

export function reviewedResult(operationId: string, status: ReviewStatus): ToolResult {
	const message = status === "pending_confirmation" ? "Waiting for approval in PennyWise on the iPhone." : "PennyWise recorded the proposal status.";
	return { ...textResult(message), structuredContent: { operation_id: operationId, status } };
}

export const reviewedUnavailable = () => textResult("Start a reviewed changes session in PennyWise and pair this connector with a compatible relay.", true);

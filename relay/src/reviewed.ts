import { textResult, type ToolResult } from "./tools";

export const REVIEWED_VERSION = 2;
export const REVIEWED_HEADER = "X-PennyWise-Reviewed-Writes";
export const PROPOSE_CATEGORY = "propose_create_category";
export const CHANGE_STATUS = "get_change_status";

const uuidPattern = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const grantPattern = /^[0-9a-f]{32}$/;
const statusValues = ["pending_confirmation", "applied", "unchanged", "refused", "cancelled", "expired", "stale"] as const;

export type ReviewStatus = typeof statusValues[number];
export type CategoryArguments = { name: string; is_income?: boolean };
export type CategoryProposal = { idempotencyKey: string; arguments: CategoryArguments };

export const REVIEWED_TOOLS = [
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

export function categoryProposal(raw: unknown): CategoryProposal | null {
	const value = record(raw);
	if (!value || Object.keys(value).some((key) => !["name", "is_income", "idempotency_key"].includes(key))) return null;
	const { name, is_income } = value;
	const idempotencyKey = uuid(value.idempotency_key);
	if (!idempotencyKey || typeof name !== "string" || name.length > 100 || !name.trim() ||
		/[\u0000-\u001f\u007f-\u009f]/.test(name) || (is_income !== undefined && typeof is_income !== "boolean")) return null;
	return { idempotencyKey, arguments: { name, ...(is_income === undefined ? {} : { is_income }) } };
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

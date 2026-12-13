import { Target, TrendingUp, Users, Calendar } from "lucide-react";
import { type FinancialPlan as FinancialPlanType } from "@/lib/api";
import { useFilters } from "@/lib/filters";
import { fmt } from "@/lib/money";
import { useTool } from "@/lib/useTool";
import { Empty, ErrorNote, Loading } from "@/components/states";
import { Badge } from "@/components/ui/badge";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";

export function FinancialPlan() {
	const { version } = useFilters();
	const res = useTool<FinancialPlanType>("get_financial_plan", {}, version);

	if (res.error) return <ErrorNote error={res.error} />;
	if (!res.data) return <Loading rows={8} />;

	const { budgets, goals, loans } = res.data;
	const hasData = budgets.length > 0 || goals.length > 0 || loans.length > 0;

	if (!hasData) {
		return <Empty>No active budgets, goals, or loans found.</Empty>;
	}

	return (
		<div className="flex flex-col gap-6">
			{/* Budgets Section */}
			<section className="flex flex-col gap-3">
				<div className="flex items-center gap-2">
					<TrendingUp className="size-5 text-primary" />
					<h2 className="text-xl font-semibold tracking-tight">Active Budgets</h2>
				</div>
				{budgets.length === 0 ? (
					<p className="text-sm text-muted-foreground">No active budgets for the current cycle.</p>
				) : (
					<div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
						{budgets.map((b) => {
							const pct = Math.min(Math.max(b.percentage_used, 0), 100);
							const isOver = b.percentage_used > 100;
							const isClose = b.percentage_used >= 80 && !isOver;
							const barColor = isOver ? "bg-destructive" : isClose ? "bg-amber-500" : "bg-primary";

							return (
								<Card key={b.name} className="flex flex-col justify-between">
									<CardHeader className="pb-2">
										<div className="flex items-start justify-between gap-2">
											<CardTitle className="text-base font-semibold">{b.name}</CardTitle>
											<Badge variant="outline">{b.period}</Badge>
										</div>
										<p className="text-xs text-muted-foreground">
											{b.start_date} – {b.end_date}
										</p>
									</CardHeader>
									<CardContent className="flex flex-col gap-3">
										<div className="flex justify-between items-baseline text-sm">
											<span className="text-muted-foreground">Spent: <strong className="text-foreground">{fmt(b.spent)}</strong></span>
											<span className="text-muted-foreground">Limit: <strong className="text-foreground">{fmt(b.limit)}</strong></span>
										</div>
										<div className="h-2 w-full overflow-hidden rounded-full bg-secondary">
											<div className={`h-full ${barColor}`} style={{ width: `${pct}%` }} />
										</div>
										<div className="flex justify-between items-center text-xs">
											<span className="text-muted-foreground">{b.percentage_used.toFixed(1)}% used</span>
											<span className={isOver ? "font-semibold text-destructive" : "text-muted-foreground"}>
												{isOver ? "Over budget" : `Remaining: ${fmt(b.remaining)}`}
											</span>
										</div>
										{b.categories.length > 0 && (
											<div className="flex flex-wrap gap-1 pt-1">
												{b.categories.map((c) => (
													<Badge key={c} variant="secondary" className="text-[10px]">{c}</Badge>
												))}
											</div>
										)}
									</CardContent>
								</Card>
							);
						})}
					</div>
				)}
			</section>

			{/* Goals Section */}
			<section className="flex flex-col gap-3">
				<div className="flex items-center gap-2">
					<Target className="size-5 text-primary" />
					<h2 className="text-xl font-semibold tracking-tight">Savings Goals</h2>
				</div>
				{goals.length === 0 ? (
					<p className="text-sm text-muted-foreground">No active savings goals.</p>
				) : (
					<div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
						{goals.map((g) => {
							const pct = Math.min(Math.max(g.percentage, 0), 100);
							const isReached = g.status === "REACHED";
							const isMissed = g.status === "MISSED";

							return (
								<Card key={g.name} className="flex flex-col justify-between">
									<CardHeader className="pb-2">
										<div className="flex items-start justify-between gap-2">
											<CardTitle className="text-base font-semibold">{g.name}</CardTitle>
											<Badge variant={isReached ? "default" : isMissed ? "destructive" : "secondary"}>
												{g.status.replace("_", " ")}
											</Badge>
										</div>
										<div className="flex items-center gap-1 text-xs text-muted-foreground">
											<Calendar className="size-3" />
											<span>Due: {g.due_date}</span>
										</div>
									</CardHeader>
									<CardContent className="flex flex-col gap-3">
										<div className="flex justify-between items-baseline text-sm">
											<span className="text-muted-foreground">Saved: <strong className="text-foreground">{fmt(g.saved)}</strong></span>
											<span className="text-muted-foreground">Target: <strong className="text-foreground">{fmt(g.target)}</strong></span>
										</div>
										<div className="h-2 w-full overflow-hidden rounded-full bg-secondary">
											<div className="h-full bg-primary" style={{ width: `${pct}%` }} />
										</div>
										<div className="flex justify-between items-center text-xs">
											<span className="text-muted-foreground">{g.percentage.toFixed(1)}%</span>
											<span className="text-muted-foreground">Remaining: {fmt(g.remaining)}</span>
										</div>
									</CardContent>
								</Card>
							);
						})}
					</div>
				)}
			</section>

			{/* Loans & Split Bills Section */}
			<section className="flex flex-col gap-3">
				<div className="flex items-center gap-2">
					<Users className="size-5 text-primary" />
					<h2 className="text-xl font-semibold tracking-tight">Personal Loans & Split Bills</h2>
				</div>
				{loans.length === 0 ? (
					<p className="text-sm text-muted-foreground">No active loans.</p>
				) : (
					<div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
						{loans.map((l, i) => {
							const isLent = l.direction === "LENT";

							return (
								<Card key={`${l.counterparty}-${i}`}>
									<CardHeader className="pb-2">
										<div className="flex items-start justify-between gap-2">
											<CardTitle className="text-base font-semibold">{l.counterparty}</CardTitle>
											<Badge variant={isLent ? "secondary" : "outline"}>
												{isLent ? "You Lent" : "You Borrowed"}
											</Badge>
										</div>
									</CardHeader>
									<CardContent className="flex flex-col gap-2">
										<div className="flex justify-between items-baseline text-sm">
											<span className="text-muted-foreground">Outstanding:</span>
											<span className="font-semibold text-foreground">{fmt(l.remaining)}</span>
										</div>
										<div className="flex justify-between items-baseline text-xs text-muted-foreground">
											<span>Original Principal:</span>
											<span>{fmt(l.principal)}</span>
										</div>
									</CardContent>
								</Card>
							);
						})}
					</div>
				)}
			</section>
		</div>
	);
}

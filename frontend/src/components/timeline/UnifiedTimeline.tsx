import { useEffect, useMemo, useState } from "react";
import { format, isToday, isYesterday } from "date-fns";
import {
  CheckCircle2, ClipboardList, FileText, Flag, History, IndianRupee, Loader2, MessageSquare,
  NotebookPen, Receipt, Ruler, Sparkles, StickyNote, UserIcon, Briefcase,
} from "lucide-react";
import api from "@/lib/api";

/** One row of the unified lead → project timeline (GET /api/timeline/lead|project/{id}). */
export interface TimelineEvent {
  id: number;
  leadId?: number | null;
  projectId?: number | null;
  projectCode?: string | null;
  category: string;
  action: string;
  title: string;
  detail?: string | null;
  refLabel?: string | null;
  amount?: number | null;
  actorName?: string | null;
  occurredAt: string;
}

export type TimelineCat = { label: string; icon: typeof History; dot: string };
export const TIMELINE_CATS: Record<string, TimelineCat> = {
  PAYMENT: { label: "Payments", icon: IndianRupee, dot: "bg-emerald-100 text-emerald-700" },
  BILLING: { label: "Billing", icon: Receipt, dot: "bg-emerald-50 text-emerald-700" },
  DOCUMENT: { label: "Documents", icon: FileText, dot: "bg-sky-100 text-sky-700" },
  QUOTATION: { label: "Quotation", icon: NotebookPen, dot: "bg-violet-100 text-violet-700" },
  MEASUREMENT: { label: "Measurement", icon: Ruler, dot: "bg-violet-50 text-violet-700" },
  APPROVAL: { label: "Approvals", icon: CheckCircle2, dot: "bg-amber-100 text-amber-800" },
  TASK: { label: "Tasks", icon: ClipboardList, dot: "bg-slate-100 text-slate-700" },
  STATUS: { label: "Status", icon: Flag, dot: "bg-rose-50 text-rose-700" },
  NOTE: { label: "Notes", icon: StickyNote, dot: "bg-yellow-50 text-yellow-800" },
  COMMUNICATION: { label: "Calls & messages", icon: MessageSquare, dot: "bg-teal-50 text-teal-700" },
  LEAD: { label: "Lead", icon: Sparkles, dot: "bg-slate-100 text-slate-600" },
  PROJECT: { label: "Project", icon: Briefcase, dot: "bg-slate-100 text-slate-600" },
};
const FILTER_ORDER = ["PAYMENT", "DOCUMENT", "QUOTATION", "APPROVAL", "TASK", "STATUS", "NOTE", "COMMUNICATION", "MEASUREMENT", "BILLING", "LEAD", "PROJECT"];
const PAGE = 80;

const dayLabel = (d: Date) => (isToday(d) ? "Today" : isYesterday(d) ? "Yesterday" : format(d, "EEE, dd MMM yyyy"));

/**
 * The whole story of a lead and the project it became, as one timeline: every change with its date,
 * time and who did it. Pass `leadId` on the lead page or `projectId` on the project page — both show the
 * same continuous history (the project's view starts with the lead's events).
 */
export default function UnifiedTimeline({ leadId, projectId, className = "" }: {
  leadId?: number | string; projectId?: number | string; className?: string;
}) {
  const [events, setEvents] = useState<TimelineEvent[]>([]);
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);
  const [filter, setFilter] = useState<string | null>(null);
  const [limit, setLimit] = useState(PAGE);

  useEffect(() => {
    const url = projectId != null ? `/timeline/project/${projectId}` : leadId != null ? `/timeline/lead/${leadId}` : null;
    if (!url) return;
    setLoading(true); setFailed(false);
    api.get<TimelineEvent[]>(url)
      .then((r) => setEvents(Array.isArray(r.data) ? r.data : []))
      .catch(() => { setEvents([]); setFailed(true); })
      .finally(() => setLoading(false));
  }, [leadId, projectId]);

  const counts = useMemo(() => {
    const c: Record<string, number> = {};
    events.forEach((e) => { c[e.category] = (c[e.category] || 0) + 1; });
    return c;
  }, [events]);

  const shown = useMemo(() => (filter ? events.filter((e) => e.category === filter) : events), [events, filter]);

  // The oldest event that belongs to a project: below it is the lead's history.
  const firstProjectEventId = useMemo(() => {
    const withProject = events.filter((e) => e.projectId);
    return withProject.length ? withProject[withProject.length - 1].id : null;
  }, [events]);
  const hasLeadHistory = events.some((e) => !e.projectId);

  const groups = useMemo(() => {
    const out: { day: string; items: TimelineEvent[] }[] = [];
    shown.slice(0, limit).forEach((e) => {
      const day = e.occurredAt ? dayLabel(new Date(e.occurredAt)) : "Undated";
      const last = out[out.length - 1];
      if (last && last.day === day) last.items.push(e); else out.push({ day, items: [e] });
    });
    return out;
  }, [shown, limit]);

  return (
    <section className={`rounded-2xl border border-slate-100 bg-white shadow-[0_1px_3px_rgba(0,0,0,0.04)] ${className}`}>
      <header className="flex flex-wrap items-center gap-2 border-b border-slate-100 px-4 py-3">
        <History className="h-5 w-5 text-emerald-700" />
        <h3 className="text-base font-semibold text-slate-900">Timeline</h3>
        <span className="text-xs text-slate-400">{events.length} event{events.length === 1 ? "" : "s"}{projectId != null && hasLeadHistory ? " · from first lead contact" : ""}</span>
      </header>

      {events.length > 0 && (
        <div className="flex gap-1.5 overflow-x-auto px-4 py-2.5 [scrollbar-width:none]">
          <Chip active={filter === null} onClick={() => setFilter(null)} label="All" count={events.length} />
          {FILTER_ORDER.filter((k) => counts[k]).map((k) => (
            <Chip key={k} active={filter === k} onClick={() => setFilter(filter === k ? null : k)} label={TIMELINE_CATS[k]?.label || k} count={counts[k]} />
          ))}
        </div>
      )}

      {loading ? (
        <div className="flex justify-center py-12 text-slate-400"><Loader2 className="h-6 w-6 animate-spin" /></div>
      ) : failed ? (
        <p className="px-4 py-10 text-center text-sm text-slate-500">Couldn't load the timeline. Refresh to try again.</p>
      ) : events.length === 0 ? (
        <div className="px-4 py-10 text-center">
          <span className="mx-auto flex h-11 w-11 items-center justify-center rounded-full bg-slate-100 text-slate-400"><History className="h-5 w-5" /></span>
          <div className="mt-2 text-sm font-semibold text-slate-600">Nothing recorded yet</div>
          <div className="text-xs text-slate-400">Payments, documents, quotations, approvals and status changes appear here as they happen.</div>
        </div>
      ) : (
        <div className="space-y-4 px-4 pb-4 pt-1">
          {groups.map((g) => (
            <div key={g.day}>
              <div className="mb-1.5 py-1 text-[11px] font-bold uppercase tracking-wide text-slate-400">{g.day}</div>
              <ol className="relative space-y-1 before:absolute before:bottom-3 before:left-[15px] before:top-3 before:w-px before:bg-slate-100">
                {g.items.map((e) => {
                  const cat = TIMELINE_CATS[e.category] || TIMELINE_CATS.LEAD;
                  const Icon = cat.icon;
                  const when = e.occurredAt ? format(new Date(e.occurredAt), "h:mm a") : "";
                  return (
                    <li key={e.id}>
                      <div className="relative flex gap-3 rounded-xl px-0 py-1.5">
                        <span className={`relative z-[1] mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-full ring-4 ring-white ${cat.dot}`}>
                          <Icon className="h-4 w-4" />
                        </span>
                        <div className="min-w-0 flex-1">
                          <div className="flex items-start gap-2">
                            <p className="min-w-0 flex-1 text-sm text-slate-800 [overflow-wrap:anywhere]">{e.title}</p>
                            <time className="shrink-0 pt-0.5 text-[11px] tabular-nums text-slate-400" dateTime={e.occurredAt}>{when}</time>
                          </div>
                          {e.detail && <p className="mt-0.5 text-xs text-slate-500 [overflow-wrap:anywhere] line-clamp-3">{e.detail}</p>}
                          <div className="mt-0.5 flex flex-wrap items-center gap-x-2 gap-y-0.5 text-[11px] text-slate-400">
                            {e.actorName && <span className="inline-flex items-center gap-1"><UserIcon className="h-3 w-3" />{e.actorName}</span>}
                            {e.refLabel && <span>· {e.refLabel}</span>}
                            <span className={`rounded-full px-1.5 py-px font-medium ${e.projectId ? "bg-emerald-50 text-emerald-700" : "bg-slate-100 text-slate-500"}`}>
                              {e.projectId ? (e.projectCode || "Project") : "Lead"}
                            </span>
                          </div>
                        </div>
                      </div>
                      {!filter && e.id === firstProjectEventId && hasLeadHistory && (
                        <div className="my-2 flex items-center gap-2 text-[11px] font-semibold text-emerald-800">
                          <span className="h-px flex-1 bg-emerald-200" />
                          <span className="rounded-full bg-emerald-50 px-2.5 py-0.5">▲ Project {e.projectCode || ""} · Lead history ▼</span>
                          <span className="h-px flex-1 bg-emerald-200" />
                        </div>
                      )}
                    </li>
                  );
                })}
              </ol>
            </div>
          ))}
          {shown.length > limit && (
            <button type="button" onClick={() => setLimit((l) => l + PAGE)}
              className="w-full rounded-lg py-2 text-xs font-semibold text-emerald-700 hover:bg-emerald-50">
              Show older ({shown.length - limit} more)
            </button>
          )}
        </div>
      )}
    </section>
  );
}

function Chip({ active, onClick, label, count }: { active: boolean; onClick: () => void; label: string; count: number }) {
  return (
    <button type="button" onClick={onClick} aria-pressed={active}
      className={`inline-flex shrink-0 items-center gap-1.5 rounded-full border px-2.5 py-1 text-xs font-medium transition-colors ${active
        ? "border-emerald-700 bg-emerald-700 text-white" : "border-slate-200 bg-white text-slate-600 hover:border-slate-300 hover:bg-slate-50"}`}>
      {label}
      <span className={`tabular-nums ${active ? "text-emerald-100" : "text-slate-400"}`}>{count}</span>
    </button>
  );
}

import { differenceInCalendarDays, differenceInMinutes, format, isThisYear } from "date-fns";
import { Link } from "react-router-dom";
import { TIMELINE_CATS } from "./UnifiedTimeline";

/** A lead's newest timeline event, as sent on the Leads list (`lead.lastActivity`). */
export interface LastActivityInfo {
  at?: string | null;
  title?: string | null;
  category?: string | null;
  actorName?: string | null;
}

/** Days without activity after which the time is highlighted. */
export const STALE_AFTER_DAYS = 7;

/** "Just now" · "12m ago" · "3h ago" · "Yesterday" · "4 days ago" · then the date. */
export function relativeWhen(d: Date, now = new Date()): string {
  const mins = differenceInMinutes(now, d);
  const days = differenceInCalendarDays(now, d);
  if (mins < 1) return "Just now";
  if (days === 0) return mins < 60 ? `${mins}m ago` : `${Math.floor(mins / 60)}h ago`;
  if (days === 1) return "Yesterday";
  if (days < STALE_AFTER_DAYS) return `${days} days ago`;
  return format(d, isThisYear(d) ? "dd MMM" : "dd MMM yyyy");
}

/**
 * "Current Activity" on the Leads list: what happened last on the lead and when. Opens the lead's
 * Timeline tab. The time turns amber once nothing has happened for {@link STALE_AFTER_DAYS} days.
 */
export default function LastActivity({ leadId, activity, compact = false }: {
  leadId: number; activity?: LastActivityInfo | null; compact?: boolean;
}) {
  if (!activity?.at) {
    return <span className="text-xs text-muted-foreground">No activity yet</span>;
  }
  const when = new Date(activity.at);
  const cat = TIMELINE_CATS[activity.category || ""] || TIMELINE_CATS.LEAD;
  const Icon = cat.icon;
  const stale = differenceInCalendarDays(new Date(), when) >= STALE_AFTER_DAYS;
  const exact = format(when, isThisYear(when) ? "dd MMM, h:mm a" : "dd MMM yyyy, h:mm a");
  const rel = relativeWhen(when);

  return (
    <Link to={`/leads/${leadId}?tab=timeline`} onClick={(e) => e.stopPropagation()}
      title={`${activity.title || ""}\n${exact}${activity.actorName ? ` · ${activity.actorName}` : ""}`}
      className={`group flex min-w-0 items-start gap-2 ${compact ? "" : "max-w-[16rem]"}`}>
      <span className={`mt-0.5 flex h-6 w-6 shrink-0 items-center justify-center rounded-full ${cat.dot}`}>
        <Icon className="h-3.5 w-3.5" />
      </span>
      <span className="min-w-0 flex-1">
        <span className="block truncate text-sm text-foreground group-hover:text-primary group-hover:underline">
          {activity.title || "Activity"}
        </span>
        <span className="block truncate text-[11px] text-muted-foreground">
          <span className={stale ? "font-semibold text-amber-700" : ""}>{rel}</span>
          {/* Once the relative label is already a date, only the time is added. */}
          {" · "}{stale ? format(when, "h:mm a") : exact}
          {activity.actorName && <> · {activity.actorName}</>}
        </span>
      </span>
    </Link>
  );
}

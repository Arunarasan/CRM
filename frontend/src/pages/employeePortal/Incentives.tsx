import { useEffect, useState } from 'react';
import { useParams } from 'react-router-dom';
import { CheckCircle2, ChevronDown, Loader2 } from 'lucide-react';
import { employeePortalApi } from '@/api/employeePortalApi';
import { RewardHistoryItem } from '@/types/employeePortal';
import { EmptyState, PortalHeader, StatusPill, inr } from './_shared';
import { useT } from '@/i18n';

const monthKey = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
const monthLabel = (key: string) => {
  const [y, m] = key.split('-').map(Number);
  return new Date(y, m - 1, 1).toLocaleString(undefined, { month: 'long', year: 'numeric' });
};
const dayLabel = (d: string | null) =>
  d ? new Date(`${d}T00:00:00`).toLocaleDateString(undefined, { day: 'numeric', month: 'short' }) : '—';

/** Lead or project incentives month by month, each work with the tasks completed on it by date. */
export default function Incentives() {
  const { t } = useT();
  const type = useParams().type === 'projects' ? 'projects' : 'leads';
  const [items, setItems] = useState<RewardHistoryItem[] | null>(null);
  const [failed, setFailed] = useState(false);
  const current = monthKey(new Date());
  const [open, setOpen] = useState<string | null>(current);

  useEffect(() => {
    setItems(null); setFailed(false);
    employeePortalApi.rewardHistory(type).then((r) => setItems(r.items)).catch(() => setFailed(true));
  }, [type]);

  // This month is always listed first, even when empty.
  const months = new Map<string, RewardHistoryItem[]>([[current, []]]);
  (items ?? []).forEach((i) => {
    if (i.month) months.set(i.month, [...(months.get(i.month) ?? []), i]);
  });
  const keys = [...months.keys()].sort().reverse();

  return (
    <div>
      <PortalHeader title={t(type === 'projects' ? 'portal.inc.projectsTitle' : 'portal.inc.leadsTitle')} />
      {failed ? <EmptyState message={t('portal.inc.loadFailed')} /> : !items ? (
        <Loader2 className="mx-auto mt-10 h-6 w-6 animate-spin text-muted-foreground" />
      ) : (
        <div className="space-y-3 p-3">
          {keys.map((key) => {
            const list = months.get(key)!;
            const total = list.reduce((s, i) => s + i.amount, 0);
            const expanded = open === key;
            return (
              <section key={key} className="overflow-hidden rounded-2xl border bg-card">
                <button onClick={() => setOpen(expanded ? null : key)} aria-expanded={expanded}
                  className="flex w-full items-center justify-between gap-3 px-4 py-3 text-left">
                  <span className="text-sm font-semibold">
                    {monthLabel(key)}
                    {list.length > 0 && <span className="font-normal text-muted-foreground"> × {list.length}</span>}
                  </span>
                  <span className="flex items-center gap-2">
                    <b className="tabular-nums">{inr(total)}</b>
                    <ChevronDown className={`h-4 w-4 transition-transform ${expanded ? 'rotate-180' : ''}`} />
                  </span>
                </button>
                {expanded && (list.length === 0 ? (
                  <p className="border-t px-4 py-4 text-sm text-muted-foreground">{t('portal.inc.none')}</p>
                ) : list.map((i) => (
                  <div key={i.id} className="border-t px-4 py-3">
                    <div className="flex items-start justify-between gap-3">
                      <div className="min-w-0">
                        <p className="break-words text-sm font-semibold">{i.name || i.code}</p>
                        {i.code && <p className="text-[11px] text-muted-foreground">{i.code}</p>}
                      </div>
                      <div className="shrink-0 text-right">
                        {i.status !== 'IN_PROGRESS' && <p className="text-sm font-bold tabular-nums">{inr(i.amount)}</p>}
                        <StatusPill status={i.status} label={i.status === 'IN_PROGRESS' ? t('portal.inc.inProgress') : undefined} />
                      </div>
                    </div>
                    <ul className="mt-2 space-y-1">
                      {i.tasks.length === 0 && <li className="text-xs text-muted-foreground">{t('portal.inc.noTasks')}</li>}
                      {i.tasks.map((task, n) => (
                        <li key={`${task.id}-${n}`} className="flex items-start gap-2 text-xs">
                          <CheckCircle2 className="mt-0.5 h-3.5 w-3.5 shrink-0 text-emerald-600" />
                          <span className="min-w-0 flex-1 break-words">{task.name}</span>
                          <span className="shrink-0 tabular-nums text-muted-foreground">{dayLabel(task.date)}</span>
                        </li>
                      ))}
                    </ul>
                  </div>
                )))}
              </section>
            );
          })}
        </div>
      )}
    </div>
  );
}

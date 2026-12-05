import { useEffect, useMemo, useState } from "react";
import { Loader2 } from "lucide-react";
import api from "@/lib/api";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { toast } from "@/components/ui/toast";
import { apiError } from "@/lib/apiError";
import { mentionedIds, type Mentionable } from "@/lib/mentions";
import { useAuth } from "@/hooks/useAuth";

interface Member { userId: number; name: string; amount: number; fixed: boolean; paid: boolean }
interface Split { pool: number; defaultPool: number; paidTotal: number; members: Member[] }

export interface PersonToAdd { userId: number; name: string; role: "PROJECT_MANAGER" | "ASSISTANT_MANAGER" | "MEMBER" }

const inr = (n: number) => `₹${Number(n || 0).toLocaleString("en-IN", { maximumFractionDigits: 2 })}`;
const round = (n: number) => Math.round(n * 100) / 100;
const PRESETS: [string, string][] = [
  ["Welcome", "welcome to the project team."],
  ["Visit site today", "please visit the site today."],
  ["Check work list", "please check the work list and start your part."],
];
const FIELD = "h-9 w-28 rounded-lg border border-slate-200 bg-white px-2 text-right text-sm tabular-nums disabled:bg-slate-50 disabled:text-slate-500";

/**
 * Adding a person (with {@code person}) or editing the project's incentive split (without it). Amounts are
 * even until the admin types one; a typed amount stays and the others share what is left.
 */
export default function ProjectIncentiveDialog({ projectId, person, team, open, onClose, onSaved }: {
  projectId: number;
  person: PersonToAdd | null;
  team: Mentionable[];
  open: boolean;
  onClose: () => void;
  onSaved: () => void;
}) {
  const { isAdmin } = useAuth();
  const [split, setSplit] = useState<Split | null>(null);
  const [pool, setPool] = useState("");
  const [fixed, setFixed] = useState<Record<number, string>>({});
  const [touched, setTouched] = useState(false);
  const [include, setInclude] = useState(false);
  const [message, setMessage] = useState("");
  const [also, setAlso] = useState<number[]>([]);
  const [saving, setSaving] = useState(false);

  const isManager = !!person && person.role !== "MEMBER";
  const joinsWork = !person || !isManager || include;
  const addId = person && joinsWork ? person.userId : null;

  useEffect(() => {
    if (!open) return;
    setInclude(false); setMessage(""); setAlso([]);
  }, [open, person?.userId]);

  useEffect(() => {
    if (!open) return;
    setSplit(null); setTouched(false);
    api.get<Split>(`/projects/${projectId}/incentive-split`, { params: addId ? { addUserId: addId } : {} })
      .then((r) => {
        setSplit(r.data);
        setPool(String(r.data.pool));
        setFixed(Object.fromEntries(r.data.members.filter((m) => m.fixed).map((m) => [m.userId, String(m.amount)])));
      })
      .catch((e) => toast.error(apiError(e, "Couldn't load the incentive split.")));
  }, [open, projectId, addId]);

  // The same rule the server pays by: paid is locked, typed amounts stay, the rest share what is left.
  const calc = useMemo(() => {
    if (!split) return null;
    const total = Number(pool) || 0;
    let left = total - split.paidTotal;
    let even = 0;
    let typed = 0;
    for (const m of split.members) {
      if (m.paid) continue;
      if (m.userId in fixed) { left -= Number(fixed[m.userId]) || 0; typed += Number(fixed[m.userId]) || 0; }
      else even += 1;
    }
    const each = even ? round(Math.max(0, left) / even) : 0;
    const over = Object.keys(fixed).length > 0 && round(split.paidTotal + typed) > total;
    return { each, even, over, unassigned: even === 0 ? round(Math.max(0, left)) : 0 };
  }, [split, pool, fixed]);

  const showMoney = !!split && split.members.length > 0 && (isAdmin || split.pool > 0);
  const others = team.filter((p) => p.userId !== person?.userId);

  const submit = async () => {
    if (calc?.over) return;
    setSaving(true);
    const change = split && {
      pool: Number(pool) || 0,
      shares: split.members.filter((m) => !m.paid && m.userId in fixed)
        .map((m) => ({ userId: m.userId, amount: Number(fixed[m.userId]) || 0 })),
    };
    try {
      if (person) {
        const text = joinsWork ? message.trim() : "";
        const mentions = new Set([...also, ...mentionedIds(text, others)]);
        const names = others.filter((p) => also.includes(p.userId) && !text.includes(`@${p.name}`)).map((p) => `@${p.name}`);
        await api.put(`/projects/${projectId}/people`, {
          userId: person.userId,
          role: person.role,
          includeInWork: include,
          split: isAdmin && touched ? change : undefined,
          message: text ? [`@${person.name}`, ...names, text].join(" ") : undefined,
          mentionUserIds: text ? [...mentions] : undefined,
        });
        toast.success(`${person.name} added`);
      } else {
        await api.put(`/projects/${projectId}/incentive-split`, change);
        toast.success("Incentive split saved");
      }
      onSaved();
      onClose();
    } catch (e) {
      toast.error(apiError(e, person ? "Could not add to the team" : "Could not save the split"));
    } finally {
      setSaving(false);
    }
  };

  return (
    <Dialog open={open} onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle>{person ? `Add ${person.name} to this project` : "Project incentive split"}</DialogTitle>
        </DialogHeader>

        {isManager && (
          <label className="flex items-start gap-2 rounded-xl bg-slate-50 p-3 text-sm text-slate-700">
            <input type="checkbox" className="mt-0.5 h-4 w-4 accent-emerald-800" checked={include} onChange={(e) => setInclude(e.target.checked)} />
            <span>Include in work and incentive
              <span className="block text-xs text-slate-500">Without this, a manager gets no share and doesn't see the team chat.</span></span>
          </label>
        )}

        {!split && <Loader2 className="mx-auto h-5 w-5 animate-spin text-slate-400" />}
        {split && !showMoney && !person && <p className="text-sm text-slate-500">Nobody is on the work task yet.</p>}

        {showMoney && split && calc && (
          <div className="space-y-2">
            <div className="flex items-center justify-between gap-2">
              <span className="text-sm font-semibold text-slate-900">Project incentive</span>
              <input type="number" min={0} className={FIELD} value={pool} disabled={!isAdmin} aria-label="Project incentive"
                onChange={(e) => { setPool(e.target.value); setTouched(true); }} />
            </div>
            <div className="space-y-1.5 border-t border-slate-100 pt-2">
              {split.members.map((m) => {
                const typed = !m.paid && m.userId in fixed;
                return (
                  <div key={m.userId} className="flex items-center gap-2">
                    <span className="min-w-0 flex-1 truncate text-sm text-slate-700">{m.name}</span>
                    <span className="text-[11px] font-medium text-slate-400">{m.paid ? "paid" : typed ? "fixed" : "even"}</span>
                    <input type="number" min={0} className={FIELD} aria-label={`Incentive for ${m.name}`}
                      disabled={!isAdmin || m.paid}
                      value={m.paid ? m.amount : typed ? fixed[m.userId] : calc.each}
                      onChange={(e) => { setFixed((f) => ({ ...f, [m.userId]: e.target.value })); setTouched(true); }} />
                  </div>
                );
              })}
            </div>
            {isAdmin && Object.keys(fixed).length > 0 && (
              <button type="button" className="text-xs font-semibold text-emerald-800 underline"
                onClick={() => { setFixed({}); setTouched(true); }}>Reset to even</button>
            )}
            {calc.over && <p className="text-xs font-medium text-rose-600">The amounts are more than the project incentive. Raise it or lower an amount.</p>}
            {!calc.over && calc.unassigned > 0 && <p className="text-xs text-amber-700">{inr(calc.unassigned)} is not given to anyone.</p>}
            {!calc.over && calc.even > 0 && calc.each === 0 && (Number(pool) || 0) > 0 && (
              <p className="text-xs text-amber-700">Nothing is left for the people on "even".</p>
            )}
          </div>
        )}

        {person && joinsWork && (
          <div className="space-y-2 border-t border-slate-100 pt-3">
            <p className="text-sm font-semibold text-slate-900">Message to team <span className="font-normal text-slate-400">(optional)</span></p>
            <div className="flex flex-wrap gap-1.5">
              {PRESETS.map(([label, text]) => (
                <button key={label} type="button" onClick={() => setMessage(text)}
                  className={`rounded-full px-3 py-1 text-xs font-medium ring-1 ${message === text ? "bg-emerald-800 text-white ring-emerald-800" : "bg-white text-slate-600 ring-slate-200"}`}>
                  {label}
                </button>
              ))}
            </div>
            <div className="rounded-xl border border-slate-200 bg-white p-2">
              <span className="text-sm font-semibold text-emerald-800">@{person.name}</span>
              <textarea rows={2} value={message} onChange={(e) => setMessage(e.target.value)} placeholder="Write a short message…"
                className="mt-1 w-full resize-none text-sm outline-none" />
            </div>
            {others.length > 0 && message.trim() && (
              <div className="flex flex-wrap items-center gap-1.5">
                <span className="text-xs text-slate-400">Also mention</span>
                {others.map((p) => {
                  const on = also.includes(p.userId);
                  return (
                    <button key={p.userId} type="button" aria-pressed={on}
                      onClick={() => setAlso((a) => (on ? a.filter((x) => x !== p.userId) : [...a, p.userId]))}
                      className={`rounded-full px-2.5 py-0.5 text-xs font-medium ring-1 ${on ? "bg-emerald-100 text-emerald-900 ring-emerald-300" : "bg-white text-slate-600 ring-slate-200"}`}>
                      @{p.name}
                    </button>
                  );
                })}
              </div>
            )}
          </div>
        )}

        <div className="flex justify-end gap-2">
          <Button type="button" variant="outline" onClick={onClose}>Cancel</Button>
          <Button type="button" onClick={submit} className="bg-emerald-800 text-white hover:bg-emerald-900"
            disabled={saving || !split || !!calc?.over || (!person && (!isAdmin || split.members.length === 0))}>
            {saving && <Loader2 className="mr-1.5 h-4 w-4 animate-spin" />}{person ? "Add to project" : "Save split"}
          </Button>
        </div>
      </DialogContent>
    </Dialog>
  );
}

import { useCallback, useEffect, useState } from "react";
import { Loader2, Trash2, UserPlus, Users, X } from "lucide-react";
import api from "@/lib/api";
import { Button } from "@/components/ui/button";
import { toast } from "@/components/ui/toast";
import ResourceSelect, { type ResourceSelection } from "@/components/workforce/ResourceSelect";
import { useAuth } from "@/hooks/useAuth";
import ProjectIncentiveDialog, { type PersonToAdd } from "./ProjectIncentiveDialog";

interface Person {
  userId: number; name: string; role: "PROJECT_MANAGER" | "ASSISTANT_MANAGER" | "MEMBER"; pickedOwn: boolean;
  tasks: { id: number; name: string; status: string }[];
}

interface Incentive { userId: number; amount: number; fixed?: boolean; state: "WAITING" | "EARNED" | "PAID"; month?: string | null }

const inr = (n: number) => `₹${Number(n || 0).toLocaleString("en-IN", { maximumFractionDigits: 0 })}`;

interface ProjectTask { id: number; taskName: string; status: string; isDeleted?: boolean }

const ROLES: [Person["role"], string][] = [
  ["PROJECT_MANAGER", "Project Manager"], ["ASSISTANT_MANAGER", "Assistant Manager"], ["MEMBER", "Team member"],
];

/**
 * Everyone on the project in one list: the managers the admin set plus anyone holding a task (office-assigned
 * or picked up by themselves). The admin changes a role, adds a person, removes one, or puts a person on /
 * takes them off a specific task here.
 */
export default function ProjectPeoplePanel({ projectId, onChanged, compact }: { projectId: number; onChanged?: () => void; compact?: boolean }) {
  const [people, setPeople] = useState<Person[]>([]);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<number | null>(null);
  const [open, setOpen] = useState(true);
  const [newSel, setNewSel] = useState<ResourceSelection | null>(null);
  const [newRole, setNewRole] = useState<Person["role"]>("MEMBER");

  const [tasks, setTasks] = useState<ProjectTask[]>([]);
  const [incentives, setIncentives] = useState<Record<number, Incentive>>({});
  const { isAdmin } = useAuth();
  // The add / split dialog: a person to add, "split" to edit amounts only, or closed.
  const [dialog, setDialog] = useState<PersonToAdd | "split" | null>(null);
  const [splitVersion, setSplitVersion] = useState(0);

  const loadTasks = useCallback(() => {
    api.get<ProjectTask[]>(`/tasks/project/${projectId}`)
      .then((r) => setTasks(r.data.filter((t) => !t.isDeleted && t.status !== "COMPLETED" && t.status !== "CANCELLED")))
      .catch(() => setTasks([]));
  }, [projectId]);
  useEffect(() => { loadTasks(); }, [loadTasks]);

  useEffect(() => {
    api.get<Incentive[]>(`/projects/${projectId}/incentives`)
      .then((r) => setIncentives(Object.fromEntries(r.data.map((i) => [i.userId, i]))))
      .catch(() => setIncentives({}));
  }, [projectId, people, splitVersion]);

  const load = useCallback(() => {
    api.get<Person[]>(`/projects/${projectId}/people`)
      .then((r) => setPeople(r.data)).catch(() => setPeople([])).finally(() => setLoading(false));
  }, [projectId]);
  useEffect(() => { load(); }, [load]);

  const save = async (userId: number, role: Person["role"], key: number) => {
    setBusy(key);
    try {
      const r = await api.put<Person[]>(`/projects/${projectId}/people`, { userId, role });
      setPeople(r.data);
      onChanged?.();
    } catch (e: any) {
      toast.error(e?.response?.data?.message || "Could not update the team");
    } finally { setBusy(null); }
  };

  const add = () => {
    if (!newSel) { toast.error("Pick an employee"); return; }
    if (newSel.resourceType !== "EMPLOYEE") { toast.error("Only employees can be added to the project team"); return; }
    setDialog({ userId: newSel.resourceId, name: newSel.name || "Employee", role: newRole });
  };

  const dialogSaved = () => {
    if (dialog !== "split") setNewSel(null);
    setSplitVersion((v) => v + 1);
    load(); loadTasks(); onChanged?.();
  };
  const anyAmount = Object.values(incentives).some((i) => i.amount > 0);

  const addToTask = async (p: Person, taskId: number) => {
    setBusy(p.userId);
    try {
      await api.post(`/employee-tasks/${taskId}/assignments`, { resources: [{ resourceType: "EMPLOYEE", resourceId: p.userId, role: "Team member" }] });
      toast.success(`${p.name} added to the task`);
      load(); loadTasks(); onChanged?.();
    } catch (e: any) {
      toast.error(e?.response?.data?.message || "Could not add to the task");
    } finally { setBusy(null); }
  };

  const takeOffTask = async (p: Person, taskId: number) => {
    setBusy(p.userId);
    try {
      await api.delete(`/employee-tasks/${taskId}/assignments/EMPLOYEE/${p.userId}`);
      load(); loadTasks(); onChanged?.();
    } catch (e: any) {
      toast.error(e?.response?.data?.message || "Could not take them off the task");
    } finally { setBusy(null); }
  };

  const remove = async (p: Person) => {
    const n = p.tasks.length;
    if (!confirm(`Remove ${p.name} from this project?${n ? ` They will be taken off ${n} task(s).` : ""}`)) return;
    setBusy(p.userId);
    try {
      const r = await api.delete<Person[]>(`/projects/${projectId}/people/${p.userId}`);
      setPeople(r.data);
      toast.success(`${p.name} removed`);
      onChanged?.();
    } catch (e: any) {
      toast.error(e?.response?.data?.message || "Could not remove");
    } finally { setBusy(null); }
  };

  const sel = "h-8 rounded-lg border border-slate-200 bg-white px-2 text-xs font-medium text-slate-700";
  return (
    <div className="border-b border-slate-100">
      <button type="button" onClick={() => setOpen(!open)} className="flex w-full items-center gap-2 px-4 py-2.5 text-left">
        <Users className="h-4 w-4 text-emerald-700" />
        <span className="text-sm font-bold text-slate-900">Project team</span>
        <span className="rounded-full bg-slate-100 px-2 py-0.5 text-[11px] font-bold text-slate-500">{people.length}</span>
        <span className="ml-auto text-xs text-slate-400">{open ? "Hide" : "Show"}</span>
      </button>
      {open && (
        <div className="space-y-2 px-4 pb-3">
          {loading ? <Loader2 className="h-4 w-4 animate-spin text-slate-400" />
            : people.length === 0 ? <p className="text-xs text-slate-400">Nobody on this project yet. Add the first person below.</p>
            : people.map((p) => (
              <div key={p.userId} className="flex flex-wrap items-center gap-2 rounded-xl border border-slate-100 bg-slate-50/60 px-3 py-2">
                <div className={`min-w-0 flex-1 ${compact ? "basis-full" : ""}`}>
                  <p className="truncate text-sm font-semibold text-slate-800">{p.name}</p>
                  <div className="mt-1 flex flex-wrap items-center gap-1">
                    {p.tasks.length === 0 && <span className="text-[11px] text-slate-400">No tasks yet</span>}
                    {p.tasks.map((t) => (
                      <span key={t.id} className="inline-flex items-center gap-1 rounded-full bg-white px-2 py-0.5 text-[11px] font-medium text-slate-600 ring-1 ring-slate-200">
                        {t.name}
                        <button type="button" disabled={busy === p.userId} onClick={() => takeOffTask(p, t.id)}
                          className="text-slate-400 hover:text-rose-600" title="Take off this task"><X className="h-3 w-3" /></button>
                      </span>
                    ))}
                    {p.pickedOwn && <span className="text-[11px] text-slate-400">· picked by themself</span>}
                  </div>
                  {incentives[p.userId] && incentives[p.userId].amount > 0 && (() => {
                    const i = incentives[p.userId];
                    const tone = i.state === "PAID" ? "bg-emerald-100 text-emerald-800" : i.state === "EARNED" ? "bg-amber-100 text-amber-800" : "bg-slate-100 text-slate-500";
                    const label = i.state === "PAID" ? "paid on a payslip" : i.state === "EARNED" ? `earned · goes on ${i.month} payslip` : "when the project's tasks are done";
                    return (
                      <p className="mt-1">
                        <span className={`inline-flex items-center rounded-full px-2 py-0.5 text-[11px] font-semibold ${tone}`}>
                          Incentive {inr(i.amount)}{i.fixed ? " (fixed)" : ""} · {label}
                        </span>
                      </p>
                    );
                  })()}
                  {anyAmount && incentives[p.userId]?.amount === 0 && incentives[p.userId].state !== "PAID" && (
                    <p className="mt-1 text-[11px] font-semibold text-amber-700">Incentive ₹0 · nothing left to share{isAdmin ? ", edit the split" : ""}</p>
                  )}
                </div>
                {!compact && <select className={sel} value="" disabled={busy === p.userId}
                  onChange={(e) => { if (e.target.value) addToTask(p, Number(e.target.value)); }}>
                  <option value="">+ Add to task…</option>
                  {tasks.filter((t) => !p.tasks.some((x) => x.id === t.id)).map((t) => <option key={t.id} value={t.id}>{t.taskName}</option>)}
                </select>}
                <select className={sel} value={p.role} disabled={busy === p.userId}
                  onChange={(e) => save(p.userId, e.target.value as Person["role"], p.userId)}>
                  {ROLES.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
                </select>
                <Button type="button" size="sm" variant="outline" disabled={busy === p.userId} onClick={() => remove(p)}
                  className="h-8 w-8 rounded-lg p-0 text-rose-600" title="Remove from project">
                  {busy === p.userId ? <Loader2 className="h-4 w-4 animate-spin" /> : <Trash2 className="h-4 w-4" />}
                </Button>
              </div>
            ))}
          <div className="flex flex-wrap items-center gap-2 pt-1">
            <div className={`flex-1 ${compact ? "basis-full" : "min-w-[200px]"}`}><ResourceSelect value={newSel} onChange={setNewSel} placeholder="Add a person…" /></div>
            <select className={sel} value={newRole} onChange={(e) => setNewRole(e.target.value as Person["role"])}>
              {ROLES.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
            </select>
            <Button type="button" size="sm" disabled={!newSel} onClick={add} className="h-8 rounded-lg bg-emerald-800 text-white hover:bg-emerald-900">
              <UserPlus className="mr-1 h-4 w-4" /> Add
            </Button>
          </div>
          {isAdmin && Object.keys(incentives).length > 0 && (
            <button type="button" onClick={() => setDialog("split")} className="text-xs font-semibold text-emerald-800 underline">
              Edit incentive split
            </button>
          )}
        </div>
      )}
      <ProjectIncentiveDialog projectId={projectId} open={dialog !== null} person={dialog === "split" ? null : dialog}
        team={people} onClose={() => setDialog(null)} onSaved={dialogSaved} />
    </div>
  );
}

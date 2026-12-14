import { useEffect, useState } from 'react';
import { Target } from 'lucide-react';
import api from '@/lib/api';
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card';
import { toast } from '@/components/ui/toast';

const RIGHTS = [
  ['edit', 'Edit all leads', 'Without this, they can edit a lead only while working a task on it.'],
  ['team', 'Assign team', 'Set who works on a lead.'],
  ['convert', 'Convert to project', 'Create the project or customer. Without this, they send it to an admin for approval.'],
  ['close', 'Mark lost / reopen', 'Close a lead as lost, reopen it, or plan a win-back.'],
  ['delete', 'Delete leads', 'Remove a lead.'],
] as const;
type Rights = Record<(typeof RIGHTS)[number][0], boolean>;

/** Admin switches for what this employee may do with leads. Everyone can view leads and add to them. */
export function LeadAccessCard({ employeeId }: { employeeId: number }) {
  const [rights, setRights] = useState<Rights | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api.get(`/hr/employees/${employeeId}/lead-access`).then((r) => setRights(r.data)).catch(() => setRights(null));
  }, [employeeId]);

  const change = (key: keyof Rights, next: boolean) => {
    setBusy(true);
    api.put(`/hr/employees/${employeeId}/lead-access`, { [key]: next })
      .then((r) => { setRights(r.data); toast.success('Lead permission updated'); })
      .catch(() => toast.error('Could not change lead permission'))
      .finally(() => setBusy(false));
  };

  if (!rights) return null;
  return (
    <Card>
      <CardHeader className="pb-3">
        <CardTitle className="flex items-center gap-2 text-base"><Target className="h-4 w-4" /> Lead permissions</CardTitle>
      </CardHeader>
      <CardContent className="space-y-3">
        <p className="text-xs text-muted-foreground">Every employee can view all leads and add notes, follow-ups and files.</p>
        {RIGHTS.map(([key, label, hint]) => (
          <label key={key} className="flex cursor-pointer items-start gap-3">
            <input type="checkbox" className="mt-0.5 h-5 w-5" checked={!!rights[key]} disabled={busy}
              onChange={(e) => change(key, e.target.checked)} />
            <span>
              <span className="block text-sm font-medium">{label}</span>
              <span className="block text-xs text-muted-foreground">{hint}</span>
            </span>
          </label>
        ))}
      </CardContent>
    </Card>
  );
}

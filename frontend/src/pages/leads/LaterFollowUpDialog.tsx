import { useEffect, useState } from "react";
import { Loader2 } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { toast } from "@/components/ui/toast";
import { apiError } from "@/lib/apiError";
import { leadApi } from "./leadApi";

export interface LaterTarget { id: number; name: string; followUpDate?: string | null; reason?: string | null }

// Local calendar date (toISOString would shift it to UTC).
const iso = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
const inDays = (n: number) => { const d = new Date(); d.setDate(d.getDate() + n); return iso(d); };
const inOneMonth = () => { const d = new Date(); d.setMonth(d.getMonth() + 1); return iso(d); };

const REASONS = ["Customer postponed", "Budget not ready", "Site not ready", "Not reachable", "Comparing quotes"];
const chip = (on: boolean) => `rounded-full px-3 py-1 text-xs font-medium ring-1 transition-colors ${
  on ? "bg-primary text-primary-foreground ring-primary" : "bg-card text-muted-foreground ring-border hover:bg-muted"}`;

/** Park a lead under Later Follow-ups, or change the date / reason of a parked one. */
export default function LaterFollowUpDialog({ target, onClose, onSaved }: {
  target: LaterTarget | null;
  onClose: () => void;
  onSaved: () => void;
}) {
  const [date, setDate] = useState("");
  const [reason, setReason] = useState("");
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    if (!target) return;
    setDate(target.followUpDate && target.followUpDate >= iso(new Date()) ? target.followUpDate : "");
    setReason(target.reason || "");
  }, [target?.id]); // eslint-disable-line react-hooks/exhaustive-deps

  const save = async () => {
    if (!target || !date || !reason.trim()) return;
    setSaving(true);
    try {
      await leadApi.moveToLater(target.id, date, reason.trim());
      toast.success(`${target.name} is in Later Follow-ups`);
      onSaved();
      onClose();
    } catch (e) {
      toast.error(apiError(e, "Couldn't move the lead."));
    } finally {
      setSaving(false);
    }
  };

  const quick: [string, string][] = [["Tomorrow", inDays(1)], ["3 days", inDays(3)], ["1 week", inDays(7)], ["1 month", inOneMonth()]];

  return (
    <Dialog open={!!target} onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent className="max-w-md">
        <DialogHeader><DialogTitle>Later follow-up · {target?.name}</DialogTitle></DialogHeader>
        <div className="space-y-2">
          <p className="text-sm font-semibold">Next follow-up date</p>
          <div className="flex flex-wrap gap-1.5">
            {quick.map(([label, value]) => (
              <button key={label} type="button" aria-pressed={date === value} className={chip(date === value)} onClick={() => setDate(value)}>{label}</button>
            ))}
          </div>
          <Input type="date" aria-label="Next follow-up date" min={iso(new Date())} value={date} onChange={(e) => setDate(e.target.value)} />
        </div>
        <div className="space-y-2">
          <p className="text-sm font-semibold">Reason</p>
          <div className="flex flex-wrap gap-1.5">
            {REASONS.map((r) => (
              <button key={r} type="button" aria-pressed={reason === r} className={chip(reason === r)} onClick={() => setReason(r)}>{r}</button>
            ))}
          </div>
          <Input aria-label="Reason" maxLength={255} placeholder="Or write a short reason" value={reason} onChange={(e) => setReason(e.target.value)} />
        </div>
        <div className="flex justify-end gap-2">
          <Button type="button" variant="outline" onClick={onClose}>Cancel</Button>
          <Button type="button" onClick={save} disabled={saving || !date || !reason.trim()}>
            {saving && <Loader2 className="mr-1.5 h-4 w-4 animate-spin" />} Save
          </Button>
        </div>
      </DialogContent>
    </Dialog>
  );
}

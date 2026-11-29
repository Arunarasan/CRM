import { useEffect, useState } from "react";
import { Loader2, RotateCcw } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { toast } from "@/components/ui/toast";
import { apiError } from "@/lib/apiError";
import { quoteWorkspaceApi } from "@/api/boqApi";

/**
 * Completed project, but the customer needs work that wasn't in the quote: reopen it. The project goes back
 * to In progress, its work tasks reopen, and the price sheet is unlocked so the extra works can be added.
 * When the customer approves the changed quote, the extra amount is billed on its own invoice.
 */
export default function ReopenProjectDialog({ projectId, open, onClose, onReopened }: {
  projectId: number | string;
  open: boolean;
  onClose: () => void;
  onReopened: (sheetOpened: boolean) => void | Promise<void>;
}) {
  const [reason, setReason] = useState("");
  const [saving, setSaving] = useState(false);
  useEffect(() => { if (open) setReason(""); }, [open]);

  const submit = async () => {
    setSaving(true);
    try {
      const res = await quoteWorkspaceApi.reopenProject(projectId, reason.trim());
      toast.success(res.sheetOpened ? "Project reopened — add the extra works to the quote." : "Project reopened.");
      onClose();
      await onReopened(!!res.sheetOpened);
    } catch (e) {
      toast.error(apiError(e, "Could not reopen the project."));
    } finally {
      setSaving(false);
    }
  };

  return (
    <Dialog open={open} onOpenChange={(v) => !v && !saving && onClose()}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2"><RotateCcw className="h-5 w-5 text-emerald-700" /> Reopen for additional work</DialogTitle>
        </DialogHeader>
        <div className="space-y-3 text-sm">
          <ol className="list-decimal space-y-1 pl-5 text-slate-600">
            <li>The project moves back to <span className="font-semibold text-slate-800">In progress</span> and its work tasks reopen for the team.</li>
            <li>The quote opens for changes — add the extra works or tick the lines that were left out.</li>
            <li>When the customer approves the change, the extra amount is billed on a new invoice.</li>
            <li>Mark it completed again when the work is done.</li>
          </ol>
          <p className="rounded-md border border-slate-200 bg-slate-50 p-2 text-xs text-slate-600">
            Payments already received, the first completion date and the warranty stay as they are.
          </p>
          <div>
            <label className="text-xs font-semibold text-slate-600">Reason <span className="text-rose-500">*</span></label>
            <textarea value={reason} onChange={(e) => setReason(e.target.value)} rows={3} maxLength={500} autoFocus
              placeholder="e.g. Customer wants 2 more curtains in the bedroom"
              className="mt-1 w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-sm text-slate-700 focus:border-emerald-500 focus:outline-none" />
          </div>
          <div className="flex justify-end gap-2 border-t border-slate-100 pt-3">
            <Button variant="outline" disabled={saving} onClick={onClose}>Cancel</Button>
            <Button disabled={saving || !reason.trim()} onClick={submit} className="bg-emerald-800 hover:bg-emerald-900 text-white">
              {saving ? <Loader2 className="w-4 h-4 mr-1.5 animate-spin" /> : <RotateCcw className="w-4 h-4 mr-1.5" />} Reopen project
            </Button>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  );
}

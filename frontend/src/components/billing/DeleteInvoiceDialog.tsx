import { useEffect, useState } from "react";
import DeleteWithRemarkDialog from "@/components/DeleteWithRemarkDialog";
import { BaseInput } from "@/components/ui/input";
import { financeApi } from "@/api/financeApi";
import { inr } from "@/components/billing/billing-ui";
import type { Invoice, InvoiceDeleteImpact } from "@/types/finance";

/** Admin delete of a wrongly made bill: lists what goes with it, then asks for a remark. */
export default function DeleteInvoiceDialog({ invoice, onClose, onDone }: {
  invoice: Invoice | null;
  onClose: () => void;
  onDone: () => void | Promise<void>;
}) {
  const [impact, setImpact] = useState<InvoiceDeleteImpact | null>(null);
  const [removePayments, setRemovePayments] = useState(true);
  const id = invoice?.id;

  useEffect(() => {
    setImpact(null);
    setRemovePayments(true);
    if (!id) return;
    let alive = true;
    financeApi.getInvoiceDeleteImpact(id).then((r) => { if (alive) setImpact(r); }).catch(() => {});
    return () => { alive = false; };
  }, [id]);

  const effects: string[] = [];
  if (impact) {
    if (impact.restock) effects.push("Product stock is added back.");
    if (impact.orderCodes.length) effects.push(`Order ${impact.orderCodes.join(", ")} is deleted with its work task.`);
    if (impact.installationTasks) effects.push("The installation task is cancelled.");
  }

  return (
    <DeleteWithRemarkDialog open={!!invoice} title={`Delete ${invoice?.invoiceNumber ?? "invoice"}`} subject="Invoice"
      hint="The bill disappears from lists and totals. Your remark and name are kept on record. This cannot be undone here."
      onClose={onClose} onDone={onDone}
      onConfirm={(reason) => {
        if (impact?.blockedReason) return Promise.reject(new Error(impact.blockedReason));
        return financeApi.deleteInvoice(id!, reason, removePayments);
      }}>
      {impact?.blockedReason && (
        <p className="rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-800">{impact.blockedReason}.</p>
      )}
      {!impact?.blockedReason && effects.length > 0 && (
        <ul className="list-disc space-y-0.5 rounded-lg border bg-slate-50 py-2 pl-7 pr-3 text-sm text-slate-700">
          {effects.map((e) => <li key={e}>{e}</li>)}
        </ul>
      )}
      {!impact?.blockedReason && !!impact?.paymentCount && (
        <label className="flex items-start gap-2 rounded-lg border px-3 py-2 text-sm">
          <BaseInput type="checkbox" className="mt-0.5 h-4 w-4 shrink-0" checked={removePayments}
            onChange={(e) => setRemovePayments(e.target.checked)} />
          <span>
            <span className="font-semibold text-slate-800">
              Also delete {impact.paymentCount === 1 ? "the payment" : `${impact.paymentCount} payments`} ({inr(impact.paymentTotal)})
            </span>
            <span className="block text-xs text-slate-500">Untick if you really received this money — it stays in Payments to link to the correct bill.</span>
          </span>
        </label>
      )}
    </DeleteWithRemarkDialog>
  );
}

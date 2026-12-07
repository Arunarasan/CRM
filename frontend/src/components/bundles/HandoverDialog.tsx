import { useEffect, useMemo, useState } from "react";
import { bundleApi, BUNDLE_STATUS_STYLES, itemsText, statusLabel, type Bundle } from "@/api/bundleApi";
import { useAuth } from "@/hooks/useAuth";
import { apiError } from "@/lib/apiError";
import { toast } from "@/components/ui/toast";
import { Button } from "@/components/ui/button";
import { Input, BaseInput } from "@/components/ui/input";
import { Dialog, DialogContent, DialogHeader, DialogTitle, DialogFooter } from "@/components/ui/dialog";
import ImageCaptureField from "@/components/ImageCaptureField";
import ProductPicker from "@/components/bundles/ProductPicker";
import { Camera } from "lucide-react";

const METHODS = [
  { v: "CASH", label: "Cash" },
  { v: "UPI", label: "UPI" },
  { v: "CARD", label: "Card" },
  { v: "BANK_TRANSFER", label: "Bank" },
];

const inr = (n: number) => `₹${n.toLocaleString("en-IN", { maximumFractionDigits: 2 })}`;

/**
 * Hand products to the customer: tick what is going out (everything ready by default, or all at once),
 * collect money, record who took them. A balance may stay due while products of the bill remain; with
 * the last ones staff must collect it all (a manager can leave it, with a reason). INSTALL orders read
 * "Mark installed".
 */
export default function HandoverDialog({ bundles, focusId, onClose, onDone }: {
  /** Candidate orders — usually every order of the bill. Closed ones are ignored. */
  bundles: Bundle[];
  /** The order the dialog was opened from (always pre-ticked). */
  focusId?: number;
  onClose: () => void;
  onDone: (updated: Bundle[]) => void;
}) {
  const { hasAnyAuthority, roleNames } = useAuth();
  const canCollect = hasAnyAuthority(["FINANCE_WRITE", "FINANCE_COLLECT"]);
  const canOverride = roleNames.includes("ROLE_ADMIN");

  const open = bundles.filter((b) => b.status !== "DELIVERED" && b.status !== "CANCELLED");
  const pendingOf = (b: Bundle) => (b.items ?? []).filter((i) => !i.deliveredAt);
  const [picked, setPicked] = useState<Set<number>>(() => {
    const ready = open.flatMap((b) => pendingOf(b).filter((i) => i.ready));
    const start = ready.length ? ready : canOverride ? open.filter((b) => b.id === focusId).flatMap(pendingOf) : [];
    return new Set(start.map((i) => i.id));
  });
  const going = open.filter((b) => pendingOf(b).some((i) => picked.has(i.id)));

  // balance per bill, and whether these are the bill's last products
  const owed = useMemo(() => {
    const bills = new Map<number, { id: number; number: string; due: number; last: boolean }>();
    open.filter((b) => b.invoiceId && pendingOf(b).some((i) => picked.has(i.id))).forEach((b) => {
      const onBill = pendingOf(b).length + (b.otherPendingOnBill ?? 0);
      const chosen = open.filter((x) => x.invoiceId === b.invoiceId)
        .reduce((n, x) => n + pendingOf(x).filter((i) => picked.has(i.id)).length, 0);
      bills.set(b.invoiceId!, { id: b.invoiceId!, number: b.invoiceNumber ?? "", due: Number(b.balanceDue ?? 0), last: chosen >= onBill });
    });
    return [...bills.values()].sort((x, y) => x.id - y.id);
  }, [open, picked]);
  const due = owed.reduce((s, x) => s + x.due, 0);
  const mustPay = owed.filter((x) => x.last).reduce((s, x) => s + x.due, 0);

  const first = open[0];
  const [to, setTo] = useState(first?.customerName && first.customerName !== "Walk-in Customer" ? first.customerName : "");
  const [amount, setAmount] = useState(mustPay > 0 ? String(mustPay) : "");
  const [method, setMethod] = useState("CASH");
  const [ref, setRef] = useState("");
  const [note, setNote] = useState("");
  const [photo, setPhoto] = useState("");
  const [showPhoto, setShowPhoto] = useState(false);
  const [allowDue, setAllowDue] = useState(false);
  const [busy, setBusy] = useState(false);
  // what must be collected changes with the ticks — suggest exactly that
  useEffect(() => { setAmount(mustPay > 0 ? String(mustPay) : ""); }, [mustPay]);

  const paying = canCollect ? Math.max(0, Number(amount) || 0) : 0;
  const left = Math.max(0, Math.round((due - paying) * 100) / 100);
  const overpay = paying > due + 0.001;
  // the server pays the oldest bill first — what stays due on bills that are being closed out
  let rest = paying;
  let shortOnLast = 0;
  owed.forEach((x) => {
    const take = Math.min(rest, x.due);
    rest -= take;
    if (x.last) shortOnLast += x.due - take;
  });
  const mustExplain = shortOnLast > 0.004;
  const notReady = open.flatMap(pendingOf).filter((i) => picked.has(i.id) && !i.ready);
  const blocked = picked.size === 0 || overpay
    || (mustExplain && (!canOverride || !allowDue || !note.trim()))
    || (notReady.length > 0 && !canOverride);

  const submit = async () => {
    setBusy(true);
    try {
      const updated = await bundleApi.handover({
        bundleIds: going.map((b) => b.id),
        itemIds: [...picked],
        deliveredTo: to.trim() || undefined,
        note: note.trim() || undefined,
        photoUrl: photo || undefined,
        payments: paying > 0 ? [{ method, amount: paying, referenceNumber: ref.trim() || undefined }] : [],
        allowBalanceDue: mustExplain && allowDue,
      });
      toast.success(`${updated.map((b) => b.code).join(", ")} ${install ? "installed" : "handed over"}${paying > 0 ? ` · ${inr(paying)} collected` : ""}.`);
      onDone(updated);
    } catch (e) {
      toast.error(apiError(e, "Could not hand over."));
      setBusy(false);
    }
  };

  const install = first?.handoverMode === "INSTALL";
  const pickupWord = install ? "Installed for" : first?.handoverMode === "DELIVERY" ? "Delivered to" : "Collected by";
  const verb = install ? "Mark installed" : "Hand over";

  return (
    <Dialog open onOpenChange={(v) => !v && onClose()}>
      <DialogContent className="max-w-md max-h-[90vh] overflow-y-auto">
        <DialogHeader><DialogTitle>{verb}{first?.invoiceNumber ? ` · Bill ${first.invoiceNumber}` : ""}</DialogTitle></DialogHeader>

        <div className="space-y-4 text-sm">
          {/* products */}
          <div>
            <div className="text-xs uppercase tracking-wide text-slate-400 mb-1.5">{install ? "Products installed" : "Products going out"}</div>
            <div className="space-y-2">
              {open.map((b) => (
                <div key={b.id} className="rounded-lg border px-3 py-1">
                  <div className="flex items-center gap-2 py-1">
                    <span className="font-mono font-bold text-slate-800">{b.code}</span>
                    <span className="text-xs text-slate-500">{itemsText(b)}</span>
                    <span className={`ml-auto rounded-full border px-2 py-0.5 text-[11px] font-medium ${BUNDLE_STATUS_STYLES[b.status] ?? ""}`}>{statusLabel(b)}</span>
                  </div>
                  <ProductPicker picked={picked} onChange={setPicked} allowUnready={canOverride}
                    text={{ selectAll: "Select all", ready: "Ready", notReady: "Not ready", delivered: install ? "Installed" : "Delivered" }}
                    items={(b.items ?? []).map((i) => ({
                      id: i.id, label: i.description, sub: `× ${Number(i.quantity)} ${i.unit ?? ""}`.trim(),
                      ready: !!i.ready, delivered: !!i.deliveredAt,
                    }))} />
                </div>
              ))}
            </div>
            {notReady.length > 0 && (
              <p className="mt-1 text-xs text-amber-700">
                {notReady.length} product{notReady.length === 1 ? " is" : "s are"} not ready
                {canOverride ? " — handing over early as manager." : "."}
              </p>
            )}
          </div>

          {/* money */}
          <div className={`rounded-lg border p-3 ${due > 0 ? "border-amber-200 bg-amber-50" : "border-emerald-200 bg-emerald-50"}`}>
            {due > 0 ? (
              <>
                <div className="flex items-baseline justify-between">
                  <span className="font-medium text-amber-900">Balance due</span>
                  <span className="text-xl font-black text-amber-900">{inr(due)}</span>
                </div>
                {owed.length > 1 && <p className="text-xs text-amber-800 mt-0.5">{owed.map((o) => `${o.number}: ${inr(o.due)}`).join(" · ")}</p>}
                {canCollect ? (
                  <div className="mt-3 space-y-2">
                    <div className="flex items-center gap-2">
                      <span className="text-xs text-slate-600 shrink-0">Collect now ₹</span>
                      <Input type="number" min={0} inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} className="h-9 bg-white" />
                    </div>
                    <div className="flex flex-wrap gap-1.5">
                      {METHODS.map((m) => (
                        <button key={m.v} type="button" onClick={() => setMethod(m.v)}
                          className={`px-3 py-1.5 rounded-md text-xs font-medium border ${method === m.v ? "bg-primary text-white border-primary" : "bg-white text-slate-600 hover:bg-slate-50"}`}>
                          {m.label}
                        </button>
                      ))}
                    </div>
                    {method !== "CASH" && (
                      <Input value={ref} onChange={(e) => setRef(e.target.value)} placeholder="Reference / UTR (optional)" className="h-9 bg-white" />
                    )}
                    {overpay && <p className="text-xs text-red-600">That is more than the balance due.</p>}
                  </div>
                ) : (
                  <p className="mt-1 text-xs text-amber-800">You can't take payments — ask billing to collect it first.</p>
                )}
                {left > 0 && !overpay && (
                  <div className="mt-3 border-t border-amber-200 pt-2">
                    <p className="text-xs font-medium text-amber-900">{inr(left)} will still be due after this.</p>
                    {!mustExplain ? (
                      <p className="text-xs text-amber-800">That is fine for now — it must be paid with the last products.</p>
                    ) : canOverride ? (
                      <label className="mt-1 flex items-center gap-2 text-xs text-amber-900">
                        <BaseInput type="checkbox" className="w-4 h-4" checked={allowDue} onChange={(e) => setAllowDue(e.target.checked)} />
                        {verb} with balance due (reason required)
                      </label>
                    ) : (
                      <p className="text-xs text-amber-800">These are the last products — collect the full balance, or ask a manager.</p>
                    )}
                  </div>
                )}
              </>
            ) : (
              <div className="flex items-center justify-between font-medium text-emerald-800">
                <span>{owed.length ? "Bill fully paid" : "No bill on these orders"}</span>
                {owed.length > 0 && <span>PAID</span>}
              </div>
            )}
          </div>

          {/* who */}
          <label className="block"><span className="text-slate-500">{pickupWord}</span>
            <Input value={to} onChange={(e) => setTo(e.target.value)} className="mt-1" placeholder="Name (optional)" /></label>
          <div className="flex gap-2">
            <Input value={note} onChange={(e) => setNote(e.target.value)}
              placeholder={mustExplain && allowDue ? "Reason for leaving a balance due" : "Note (optional)"} className="flex-1" />
            <Button type="button" variant="outline" onClick={() => setShowPhoto((v) => !v)}><Camera className="w-4 h-4 mr-1" />{photo ? "Photo added" : "Photo"}</Button>
          </div>
          {showPhoto && (
            <div className="max-w-xs"><ImageCaptureField module="BUNDLE" value={photo} onChange={(r) => setPhoto(r.url)} label={install ? "Installed photo" : "Handover photo"} allowEdit /></div>
          )}
        </div>

        <DialogFooter>
          <Button variant="outline" onClick={onClose}>Cancel</Button>
          <Button disabled={busy || blocked} onClick={submit}>
            {busy ? "Saving…" : paying > 0 ? `Collect ${inr(paying)} & ${verb.toLowerCase()}` : `${verb} (${picked.size} product${picked.size === 1 ? "" : "s"})`}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

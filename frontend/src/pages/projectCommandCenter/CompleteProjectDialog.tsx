import { useEffect, useState } from "react";
import { CheckCircle2, Loader2, X, AlertTriangle, IndianRupee } from "lucide-react";
import api from "@/lib/api";
import ImageCaptureField from "@/components/ImageCaptureField";
import { resolveFileUrl } from "@/lib/uploadFile";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { toast } from "@/components/ui/toast";
import { apiError } from "@/lib/apiError";

type Closeout = {
  hasWorkLines: boolean;
  executionPercent: number;
  installationPercent: number | null;
  hasInstallation: boolean;
  contractValue: number;
  agreedReduction: number;
  paid: number;
  awaitingApproval: number;
  pending: number;
  paymentConfirmedDirectly: boolean;
  canDiscount: boolean;
};

const METHODS: [string, string][] = [["CASH", "Cash"], ["UPI", "UPI"], ["BANK_TRANSFER", "Bank transfer"], ["CHEQUE", "Cheque"], ["CARD", "Card"]];
const REASONS: [string, string][] = [["BARGAINING", "Customer bargaining"], ["COMPENSATION", "Compensation"], ["ROUND_OFF", "Round-off"], ["OTHER", "Other"]];
const inr = (n: number) => "₹" + Math.round(n || 0).toLocaleString("en-IN");

/**
 * "Mark Completed" close-out: handover photos, the work confirmations (ticking them finishes every open
 * execution / installation step), the money — collect now, and leave the rest for later or give it as a
 * discount — and the client / delivery confirmations. One submit does it all; any failure changes nothing.
 */
export default function CompleteProjectDialog({ projectId, open, onClose, onCompleted }: {
  projectId: number;
  open: boolean;
  onClose: () => void;
  onCompleted: () => void | Promise<void>;
}) {
  const [info, setInfo] = useState<Closeout | null>(null);
  const [photos, setPhotos] = useState<string[]>([]);
  const [executionDone, setExecutionDone] = useState(false);
  const [installationDone, setInstallationDone] = useState(false);
  const [clientApproved, setClientApproved] = useState(false);
  const [productsDelivered, setProductsDelivered] = useState(false);
  const [collect, setCollect] = useState("");
  const [method, setMethod] = useState("CASH");
  const [reference, setReference] = useState("");
  const [balanceAction, setBalanceAction] = useState<"LATER" | "DISCOUNT">("LATER");
  const [reasonCode, setReasonCode] = useState("BARGAINING");
  const [reason, setReason] = useState("");
  const [notes, setNotes] = useState("");
  const [saving, setSaving] = useState(false);
  // Set when the readiness checklist blocks completion — lets the user override it explicitly.
  const [blocked, setBlocked] = useState<string | null>(null);

  useEffect(() => {
    if (!open) return;
    setPhotos([]); setExecutionDone(false); setInstallationDone(false); setClientApproved(false); setProductsDelivered(false);
    setCollect(""); setMethod("CASH"); setReference(""); setBalanceAction("LATER"); setReasonCode("BARGAINING"); setReason("");
    setNotes(""); setBlocked(null); setInfo(null);
    api.get<Closeout>(`/projects/${projectId}/closeout`)
      .then((r) => { setInfo(r.data); setCollect(r.data.pending > 0 ? String(Math.round(r.data.pending * 100) / 100) : ""); })
      .catch((e) => toast.error(apiError(e, "Couldn't load the project's work and payment status.")));
  }, [open, projectId]);

  const pending = Number(info?.pending ?? 0);
  const collectNum = Math.max(0, Number(collect) || 0);
  const balance = Math.max(0, Math.round((pending - collectNum) * 100) / 100);
  const overCollect = collectNum > pending + 0.004;
  const needsInstall = !!info?.hasInstallation;
  const workTicked = executionDone && (!needsInstall || installationDone);
  const discountOk = balanceAction !== "DISCOUNT" || balance <= 0 || reasonCode !== "OTHER" || reason.trim().length > 0;
  const ready = !!info && clientApproved && productsDelivered && !overCollect && discountOk;

  const submit = async (force = false) => {
    if (!ready) return;
    setSaving(true);
    try {
      const { data } = await api.post(`/projects/${projectId}/closeout`, {
        executionDone, installationDone: needsInstall && installationDone, clientApproved, productsDelivered,
        notes: notes || undefined, photoUrls: photos, force,
        collectAmount: collectNum, paymentMethod: collectNum > 0 ? method : undefined, paymentReference: reference || undefined,
        balanceAction, discountReasonCode: balanceAction === "DISCOUNT" ? reasonCode : undefined,
        discountReason: balanceAction === "DISCOUNT" ? reason || undefined : undefined,
      });
      const parts = ["Project completed and handed over"];
      if (collectNum > 0) parts.push(`${inr(collectNum)} ${data?.paymentStatus === "PENDING_APPROVAL" ? "sent for approval" : "collected"}`);
      if (data?.discount > 0) parts.push(`${inr(data.discount)} given as discount`);
      if (data?.collectLater > 0) parts.push(`${inr(data.collectLater)} to collect later`);
      toast.success(parts.join(" · ") + ".");
      onClose();
      await onCompleted();
    } catch (e) {
      const msg = apiError(e, "Could not complete the project.");
      if (/ready to complete/i.test(msg)) setBlocked(msg);
      else toast.error(msg);
    } finally {
      setSaving(false);
    }
  };

  const Tick = ({ checked, onChange, title, desc }: { checked: boolean; onChange: (v: boolean) => void; title: string; desc: React.ReactNode }) => (
    <label className={`flex items-start gap-2.5 rounded-xl border p-3 cursor-pointer transition ${checked ? "border-emerald-200 bg-emerald-50/50" : "border-slate-100"}`}>
      <input type="checkbox" className="mt-0.5 h-4 w-4 accent-emerald-600" checked={checked} onChange={(e) => onChange(e.target.checked)} />
      <span className="min-w-0">
        <span className="block text-sm font-semibold text-slate-800">{title}</span>
        <span className="block text-xs text-slate-500">{desc}</span>
      </span>
    </label>
  );

  const pctTag = (n: number | null | undefined) => (
    <span className={`ml-1 rounded-full px-1.5 py-px text-[10px] font-bold ${Number(n) >= 100 ? "bg-emerald-100 text-emerald-700" : "bg-amber-100 text-amber-700"}`}>{Math.round(Number(n) || 0)}%</span>
  );

  return (
    <Dialog open={open} onOpenChange={(v) => !v && !saving && onClose()}>
      <DialogContent className="max-w-lg max-h-[90vh] overflow-y-auto">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2"><CheckCircle2 className="h-5 w-5 text-emerald-600" /> Complete &amp; hand over</DialogTitle>
        </DialogHeader>
        {!info ? (
          <div className="flex items-center justify-center py-10 text-sm text-slate-500"><Loader2 className="h-4 w-4 mr-2 animate-spin" /> Loading…</div>
        ) : (
        <div className="space-y-5">
          {/* ---- Handover photos ---- */}
          <div>
            <Label className="text-xs font-semibold text-slate-600">Handover photos</Label>
            {photos.length > 0 && <div className="mt-1.5 flex flex-wrap gap-2 items-start">
              {photos.map((p) => (
                <div key={p} className="relative">
                  <img src={resolveFileUrl(p)} alt="Handover" className="h-20 w-20 rounded-xl object-cover border border-slate-100" />
                  <button type="button" className="absolute -top-1.5 -right-1.5 rounded-full bg-white shadow p-0.5 text-slate-500 hover:text-rose-600"
                    onClick={() => setPhotos((ps) => ps.filter((x) => x !== p))}><X className="h-3 w-3" /></button>
                </div>
              ))}
            </div>}
            <div className="mt-1.5">
              <ImageCaptureField key={photos.length} module="HANDOVER" label={photos.length ? "Add another photo" : "Add photo"}
                onChange={({ url }) => url && setPhotos((ps) => [...ps, url])} />
            </div>
            <p className="mt-1 text-[11px] text-slate-400">Finished work, installed products, the client at handover — saved to the project's Documents.</p>
          </div>

          {/* ---- Work ---- */}
          <section className="space-y-2">
            <h3 className="text-xs font-bold uppercase tracking-wide text-slate-500">Work</h3>
            <Tick checked={executionDone} onChange={setExecutionDone}
              title="Execution work completed"
              desc={<>Now at {pctTag(info.executionPercent)} — ticking marks every open work step done (100%).</>} />
            {needsInstall && (
              <Tick checked={installationDone} onChange={setInstallationDone}
                title="Installation completed"
                desc={<>Now at {pctTag(info.installationPercent)} — ticking completes every installation check.</>} />
            )}
            {!workTicked && (
              <p className="text-[11px] text-slate-400">Leave unticked to complete with the work bars as they are.</p>
            )}
          </section>

          {/* ---- Payment ---- */}
          <section className="space-y-3">
            <h3 className="text-xs font-bold uppercase tracking-wide text-slate-500">Payment</h3>
            <div className="grid grid-cols-3 divide-x divide-slate-100 rounded-xl border border-slate-100 bg-slate-50/60 text-center">
              <div className="px-2 py-2"><div className="text-[11px] text-slate-500">Contract</div><div className="text-sm font-bold text-slate-800">{inr(info.contractValue - (info.agreedReduction || 0))}</div></div>
              <div className="px-2 py-2"><div className="text-[11px] text-slate-500">Paid</div><div className="text-sm font-bold text-emerald-700">{inr(info.paid)}</div></div>
              <div className="px-2 py-2"><div className="text-[11px] text-slate-500">Pending</div><div className={`text-sm font-bold ${pending > 0 ? "text-amber-700" : "text-emerald-700"}`}>{inr(pending)}</div></div>
            </div>
            {info.awaitingApproval > 0 && (
              <p className="text-[11px] text-slate-500">{inr(info.awaitingApproval)} already entered is waiting for approval and isn't counted as paid yet.</p>
            )}

            {pending > 0 ? (
              <>
                <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                  <div>
                    <Label className="text-xs font-semibold text-slate-600">Collected now</Label>
                    <div className="relative mt-1">
                      <IndianRupee className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-slate-400" />
                      <Input type="text" inputMode="decimal" value={collect}
                        onChange={(e) => setCollect(e.target.value.replace(/[^\d.]/g, "").replace(/^(\d*\.?\d{0,2}).*$/, "$1"))}
                        className="pl-7" placeholder="0" />
                    </div>
                    {overCollect && <p className="mt-1 text-[11px] text-rose-600">More than the pending {inr(pending)}.</p>}
                  </div>
                  {collectNum > 0 && (
                    <div>
                      <Label className="text-xs font-semibold text-slate-600">Received by</Label>
                      <select value={method} onChange={(e) => setMethod(e.target.value)}
                        className="mt-1 h-10 w-full rounded-lg border border-slate-200 bg-white px-2 text-sm text-slate-700">
                        {METHODS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
                      </select>
                    </div>
                  )}
                </div>
                {collectNum > 0 && method !== "CASH" && (
                  <Input value={reference} onChange={(e) => setReference(e.target.value)} placeholder="Reference / transaction ID (optional)" maxLength={100} />
                )}
                {collectNum > 0 && !info.paymentConfirmedDirectly && (
                  <p className="text-[11px] text-slate-500">This payment goes to finance for approval before it counts as paid.</p>
                )}

                {balance > 0 && !overCollect && (
                  <div className="rounded-xl border border-amber-200 bg-amber-50/60 p-3 space-y-2">
                    <p className="text-sm font-semibold text-amber-900">Balance {inr(balance)}</p>
                    <label className="flex items-start gap-2 text-sm cursor-pointer">
                      <input type="radio" name="balance" className="mt-1 accent-emerald-600" checked={balanceAction === "LATER"} onChange={() => setBalanceAction("LATER")} />
                      <span><span className="font-medium text-slate-800">Collect later</span>
                        <span className="block text-xs text-slate-500">Completed, but shown as not fully paid until the balance comes in.</span></span>
                    </label>
                    <label className={`flex items-start gap-2 text-sm ${info.canDiscount ? "cursor-pointer" : "opacity-50"}`}>
                      <input type="radio" name="balance" className="mt-1 accent-emerald-600" disabled={!info.canDiscount}
                        checked={balanceAction === "DISCOUNT"} onChange={() => setBalanceAction("DISCOUNT")} />
                      <span><span className="font-medium text-slate-800">Give as discount</span>
                        <span className="block text-xs text-slate-500">{info.canDiscount ? "Nothing more to collect — the balance is written off with a credit note." : "Only an admin can give a discount."}</span></span>
                    </label>
                    {balanceAction === "DISCOUNT" && (
                      <div className="grid grid-cols-1 sm:grid-cols-2 gap-2 pt-1">
                        <select value={reasonCode} onChange={(e) => setReasonCode(e.target.value)}
                          className="h-10 w-full rounded-lg border border-slate-200 bg-white px-2 text-sm text-slate-700">
                          {REASONS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
                        </select>
                        <Input value={reason} onChange={(e) => setReason(e.target.value)} maxLength={200}
                          placeholder={reasonCode === "OTHER" ? "Note (required)" : "Note (optional)"} />
                      </div>
                    )}
                  </div>
                )}
              </>
            ) : (
              <p className="text-xs text-emerald-700">Fully paid — nothing pending.</p>
            )}
          </section>

          {/* ---- Handover ---- */}
          <section className="space-y-2">
            <h3 className="text-xs font-bold uppercase tracking-wide text-slate-500">Handover</h3>
            <Tick checked={clientApproved} onChange={setClientApproved} title="Client approved" desc="The client has checked and accepted the finished work." />
            <Tick checked={productsDelivered} onChange={setProductsDelivered} title="All products delivered" desc="Every product on the order has been supplied and installed." />
          </section>

          <div>
            <Label className="text-xs font-semibold text-slate-600">Notes</Label>
            <textarea value={notes} onChange={(e) => setNotes(e.target.value)} rows={2} maxLength={400}
              placeholder="Optional — anything to remember about the handover"
              className="mt-1 w-full rounded-lg border border-slate-200 bg-white px-3 py-2 text-sm text-slate-700 focus:border-emerald-400 focus:outline-none" />
          </div>
          {blocked && (
            <div className="rounded-xl border border-amber-200 bg-amber-50 p-3 text-xs text-amber-800 space-y-2">
              <p className="flex items-start gap-1.5"><AlertTriangle className="h-4 w-4 shrink-0" /><span>{blocked}</span></p>
              <Button size="sm" variant="outline" disabled={saving} onClick={() => submit(true)}>Complete anyway</Button>
            </div>
          )}
          <div className="sticky bottom-0 -mx-6 -mb-6 flex justify-end gap-2 border-t border-slate-100 bg-white px-6 py-3">
            <Button variant="outline" disabled={saving} onClick={onClose}>Cancel</Button>
            <Button disabled={!ready || saving} onClick={() => submit(false)}>
              {saving ? <Loader2 className="w-4 h-4 mr-1.5 animate-spin" /> : <CheckCircle2 className="w-4 h-4 mr-1.5" />}
              Mark Completed
            </Button>
          </div>
        </div>
        )}
      </DialogContent>
    </Dialog>
  );
}

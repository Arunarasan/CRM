import { useEffect, useState } from "react";
import { Check, ExternalLink, FileText, Link2, Link2Off, Loader2, MessageCircle, RefreshCw, Share2 } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { toast } from "@/components/ui/toast";
import { quotationApi, type QuoteShareState } from "@/api/quotationApi";
import { financeApi, type InvoiceShareState } from "@/api/financeApi";
import { quoteLink } from "@/pages/leads/quote/ShareQuoteDialog";
import LinkShareOptions, { type ShareChannel } from "@/components/share/LinkShareOptions";
import { fetchCompanyProfile } from "@/lib/companyProfile";
import type { Invoice } from "@/types/finance";

const inr = (v?: number | null) => "₹" + Number(v ?? 0).toLocaleString("en-IN", { maximumFractionDigits: 2 });

/** Public invoice link: the website serves /invoice/:token at the site root (the CRM lives under /crm). */
export const invoiceLink = (token: string) => `${window.location.origin}/invoice/${token}`;

/**
 * "Share" on a project invoice row.
 *  1. Invoice link (/invoice/{token}) — the customer sees THIS invoice: items, total, paid, balance, print/PDF.
 *     Made on first share and reused; can be turned off or replaced. Copy · WhatsApp · SMS · Email · device share.
 *  2. Quotation link — show / hide the invoice PDF on the customer's quotation link (/q/{token}), and share that.
 *  3. Send the invoice PDF on WhatsApp (was the round chat icon on the row).
 * Every send is logged on the unified timeline.
 */
export default function InvoiceShareDialog({
  invoice, project, canWrite, busy, onToggle, onSendPdf, onClose,
}: {
  invoice: Invoice;
  project: any;
  canWrite: boolean;
  busy: boolean;
  onToggle: (enabled: boolean) => void;
  onSendPdf?: () => void;
  onClose: () => void;
}) {
  const inv: any = invoice;
  const quoteId: number | undefined = inv.quotation?.id ?? project?.quotation?.id;
  const quoteNumber: string | undefined = inv.quotation?.quotationNumber ?? project?.quotation?.quotationNumber;
  const customer: any = project?.customer || inv.customer || {};
  const phone: string = customer.whatsappNumber || customer.phone || "";
  const email: string = customer.email || "";
  const [company, setCompany] = useState("JB Decor");
  useEffect(() => { fetchCompanyProfile().then((c) => c?.name && setCompany(c.name)).catch(() => {}); }, []);

  // ---- 1. Invoice link ----
  const [invState, setInvState] = useState<InvoiceShareState | null>(null);
  const [invBusy, setInvBusy] = useState<string | null>("load");
  useEffect(() => {
    setInvBusy("load");
    financeApi.getInvoiceShare(invoice.id).then(setInvState).catch(() => setInvState(null)).finally(() => setInvBusy(null));
  }, [invoice.id]);

  const invAction = async (kind: "make" | "on" | "off" | "new") => {
    if (kind === "new" && !window.confirm("Make a new invoice link? The link already sent will stop working.")) return;
    if (kind === "off" && !window.confirm("Turn the invoice link off? The customer won't be able to open it.")) return;
    setInvBusy(kind);
    try {
      const next = kind === "make" ? await financeApi.shareInvoice(invoice.id)
        : kind === "new" ? await financeApi.regenerateInvoiceShare(invoice.id)
        : await financeApi.setInvoiceShareEnabled(invoice.id, kind === "on");
      setInvState(next);
      if (kind === "new") toast.success("New link made — the old one no longer works");
      if (kind === "off") toast.success("Invoice link turned off");
    } catch (e: any) {
      toast.error(e?.response?.data?.message || "Could not change the invoice link.");
    } finally { setInvBusy(null); }
  };
  const logInvoice = (channel: ShareChannel) => {
    financeApi.logInvoiceShare(invoice.id, channel).catch(() => { /* best effort */ });
  };

  const iLink = invState?.shareToken ? invoiceLink(invState.shareToken) : "";
  const iLive = !!iLink && !!invState?.shareEnabled;
  const bal = Number(invoice.balanceDue || 0);
  const invoiceMessage = (link: string, viaQuote = false) => [
    customer.name ? `Dear ${customer.name},` : "Dear Customer,",
    "",
    `Your invoice *${invoice.invoiceNumber}* for *${inr(invoice.totalAmount)}*`
      + (bal > 0 ? ` — balance due ${inr(bal)}.` : " — paid in full. Thank you!"),
    viaQuote ? "View and download it, with your quotation, here:" : "View, print or download it here:",
    link,
    "",
    `— ${company}`,
  ].join("\n");

  // ---- 2. Quotation link ----
  const [qState, setQState] = useState<QuoteShareState | null>(null);
  const [qLoading, setQLoading] = useState(!!quoteId);
  const [qBusy, setQBusy] = useState(false);
  useEffect(() => {
    if (!quoteId) return;
    setQLoading(true);
    quotationApi.getShare(quoteId).then(setQState).catch(() => setQState(null)).finally(() => setQLoading(false));
  }, [quoteId]);
  const makeQuoteLink = async () => {
    if (!quoteId) return;
    setQBusy(true);
    try {
      setQState(qState?.shareToken ? await quotationApi.setShareEnabled(quoteId, true) : await quotationApi.share(quoteId));
    } catch (e: any) {
      toast.error(e?.response?.data?.message || "Could not make the quotation link.");
    } finally { setQBusy(false); }
  };
  const logViaQuote = (channel: ShareChannel) => {
    if (quoteId) quotationApi.logShare(quoteId, channel, invoice.id).catch(() => { /* best effort */ });
  };
  const onQuote = !!invoice.shareOnQuote;
  const qLink = qState?.shareToken ? quoteLink(qState.shareToken) : "";
  const qLive = onQuote && !!qLink && !!qState?.shareEnabled;
  const subject = `Invoice ${invoice.invoiceNumber} — ${company}`;

  return (
    <Dialog open onOpenChange={(o) => !o && onClose()}>
      <DialogContent className="max-w-lg max-h-[92vh] overflow-y-auto">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2"><Share2 className="h-5 w-5" /> Share {invoice.invoiceNumber}</DialogTitle>
        </DialogHeader>

        {/* 1. Invoice link */}
        <section className="space-y-2">
          <div className="flex items-center justify-between text-xs">
            <span className="flex items-center gap-1.5 font-semibold text-foreground"><FileText className="h-3.5 w-3.5" /> Invoice link</span>
            {iLink && <span className={invState?.shareEnabled ? "text-emerald-700" : "text-destructive"}>{invState?.shareEnabled ? "Active" : "Turned off"}</span>}
          </div>
          <p className="text-xs text-muted-foreground">Opens only this invoice — items, total, paid and balance — no login. The customer can print or save it as PDF.</p>
          {invBusy === "load" ? (
            <div className="flex items-center gap-2 text-sm text-muted-foreground"><Loader2 className="h-4 w-4 animate-spin" /> Loading…</div>
          ) : !iLink ? (
            <Button className="h-9" onClick={() => invAction("make")} disabled={!!invBusy}>
              {invBusy === "make" ? <Loader2 className="h-4 w-4 animate-spin" /> : <Link2 className="h-4 w-4" />} Create invoice link
            </Button>
          ) : (
            <>
              <div className="flex gap-1.5">
                <input readOnly value={iLink} onFocus={(e) => e.currentTarget.select()} aria-label="Invoice link"
                  className={`h-9 min-w-0 flex-1 rounded-md border bg-muted/40 px-2.5 text-sm ${iLive ? "" : "line-through text-muted-foreground"}`} />
                <Button size="sm" variant="outline" className="h-9" asChild>
                  <a href={iLink} target="_blank" rel="noopener noreferrer" aria-label="Open invoice link"><ExternalLink className="h-4 w-4" /></a>
                </Button>
              </div>
              {iLive && (
                <LinkShareOptions link={iLink} message={invoiceMessage(iLink)} phone={phone} email={email}
                  subject={subject} onShared={logInvoice} />
              )}
              <div className="flex flex-wrap gap-x-4 gap-y-1 text-xs">
                {!canWrite ? null : iLive ? (
                  <button type="button" onClick={() => invAction("off")} disabled={!!invBusy}
                    className="inline-flex items-center gap-1 text-muted-foreground hover:text-destructive">
                    {invBusy === "off" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Link2Off className="h-3.5 w-3.5" />} Turn link off
                  </button>
                ) : (
                  <button type="button" onClick={() => invAction("on")} disabled={!!invBusy}
                    className="inline-flex items-center gap-1 text-primary hover:underline">
                    {invBusy === "on" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Check className="h-3.5 w-3.5" />} Turn link on
                  </button>
                )}
                {canWrite && (
                  <button type="button" onClick={() => invAction("new")} disabled={!!invBusy}
                    className="inline-flex items-center gap-1 text-muted-foreground hover:text-foreground">
                    {invBusy === "new" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <RefreshCw className="h-3.5 w-3.5" />} New link
                  </button>
                )}
              </div>
            </>
          )}
        </section>

        {/* 2. Quotation link */}
        {quoteId && (
          <section className="space-y-2 border-t pt-3">
            <div className="flex flex-wrap items-center gap-2">
              <Link2 className="h-4 w-4 shrink-0 text-muted-foreground" />
              <div className="min-w-0 flex-1 text-sm">
                <div className="font-medium">{onQuote ? "Also on the quotation link" : "Not on the quotation link"}</div>
                <div className="text-xs text-muted-foreground">
                  {quoteNumber ? `Quotation ${quoteNumber} — ` : ""}the invoice PDF is listed under the quote.
                </div>
              </div>
              {canWrite && (
                busy ? <Loader2 className="h-4 w-4 animate-spin text-muted-foreground" /> : (
                  <div className="flex gap-1.5">
                    {onQuote && (
                      <Button size="sm" variant="outline" className="h-8" onClick={() => onToggle(true)} title="Refresh the shared PDF (after a payment or change)">
                        <RefreshCw className="h-3.5 w-3.5" /> Update PDF
                      </Button>
                    )}
                    <Button size="sm" variant="outline" className="h-8" onClick={() => onToggle(!onQuote)}>
                      {onQuote ? "Remove" : "Show on quote link"}
                    </Button>
                  </div>
                )
              )}
            </div>
            {onQuote && (qLoading ? (
              <div className="flex items-center gap-2 text-sm text-muted-foreground"><Loader2 className="h-4 w-4 animate-spin" /> Loading the link…</div>
            ) : qLive ? (
              <div className="space-y-2">
                <div className="flex gap-1.5">
                  <input readOnly value={qLink} onFocus={(e) => e.currentTarget.select()} aria-label="Quotation link"
                    className="h-9 min-w-0 flex-1 rounded-md border bg-muted/40 px-2.5 text-sm" />
                  <Button size="sm" variant="outline" className="h-9" asChild>
                    <a href={qLink} target="_blank" rel="noopener noreferrer" aria-label="Open quotation link"><ExternalLink className="h-4 w-4" /></a>
                  </Button>
                </div>
                <LinkShareOptions link={qLink} message={invoiceMessage(qLink, true)} phone={phone} email={email}
                  subject={subject} onShared={logViaQuote} />
              </div>
            ) : (
              <div className="flex flex-wrap items-center gap-2 rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-900">
                <span className="min-w-0 flex-1">
                  {qState?.shareToken ? "The quotation link is turned off." : "The quotation hasn't been shared yet, so it has no link."}
                </span>
                <Button size="sm" variant="outline" className="h-8 bg-white" onClick={makeQuoteLink} disabled={qBusy}>
                  {qBusy && <Loader2 className="h-3.5 w-3.5 animate-spin" />} {qState?.shareToken ? "Turn link on" : "Make the link"}
                </Button>
              </div>
            ))}
          </section>
        )}

        {/* 3. The PDF itself on WhatsApp (was the round chat icon on the row) */}
        {onSendPdf && phone && (
          <div className="border-t pt-3">
            <Button variant="outline" className="h-9 w-full" onClick={() => { onSendPdf(); logInvoice("WHATSAPP"); }}>
              <MessageCircle className="h-4 w-4 text-[#1F7A4D]" /> Send invoice PDF on WhatsApp
            </Button>
          </div>
        )}
      </DialogContent>
    </Dialog>
  );
}

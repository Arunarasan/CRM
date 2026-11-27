import { useEffect, useState } from 'react'
import { useParams } from 'react-router-dom'
import { AlertCircle, BadgeCheck, CalendarDays, Download, FileText, Loader2, Printer } from 'lucide-react'
import { publicApi, type SharedInvoice } from '@/api/publicApi'
import { useSite } from '@/hooks/useSiteSettings'
import { useSeo } from '@/hooks/useSeo'
import { ContactButtons, Shell } from './ViewQuote'

/**
 * Public, no-login invoice page — reached only through the link sent from the CRM's invoice "Share"
 * (/invoice/:token). The token is the credential and opens this one invoice, read-only: number, items,
 * totals, paid and balance. The customer can print it or save it as PDF. Same letterhead as the quote page.
 */
export default function ViewInvoice() {
  const { token = '' } = useParams()
  const site = useSite()
  const [data, setData] = useState<SharedInvoice | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<string | null>(null)

  // Private, per-customer link — keep it out of search indexes entirely.
  useSeo({ title: 'Your Invoice', description: `Invoice from ${site.name}.`, noIndex: true })

  useEffect(() => {
    setLoading(true)
    publicApi.invoice(token)
      .then((d) => { setData(d); setError(null) })
      .catch((e) => setError(e?.response?.data?.message || 'This invoice link is not valid or has been turned off.'))
      .finally(() => setLoading(false))
  }, [token])

  if (loading) {
    return (
      <Shell site={site}>
        <div className="flex min-h-[50vh] items-center justify-center"><Loader2 className="h-8 w-8 animate-spin text-gold" /></div>
      </Shell>
    )
  }
  if (error || !data) {
    return (
      <Shell site={site}>
        <div className="mx-auto mt-16 max-w-md rounded-2xl bg-white p-8 text-center shadow-sm">
          <AlertCircle className="mx-auto h-10 w-10 text-gold" />
          <h1 className="mt-4 font-serif text-xl font-semibold text-forest">Link not available</h1>
          <p className="mt-2 text-sm text-forest/60">{error}</p>
          <ContactButtons site={site} className="mt-5 justify-center" />
        </div>
      </Shell>
    )
  }

  const paid = Number(data.balanceDue ?? 0) <= 0
  return (
    <Shell site={site}>
      <div className="mx-auto max-w-4xl space-y-4 pb-24 print:space-y-3 print:pb-0">
        {paid && (
          <div className="flex items-center gap-2 rounded-xl border border-emerald-200 bg-emerald-50 px-4 py-3 text-sm text-emerald-800 print:hidden">
            <BadgeCheck className="h-4 w-4 shrink-0" /> This invoice is paid in full. Thank you!
          </div>
        )}
        <HeaderCard data={data} />
        <Items data={data} />
        <Summary data={data} />
        {data.terms && data.terms.trim() && (
          <section className="rounded-2xl bg-white p-5 shadow-sm sm:p-6 print:shadow-none">
            <h2 className="font-serif text-lg font-semibold text-forest">Terms</h2>
            <p className="mt-2 whitespace-pre-line text-sm leading-relaxed text-forest/70">{data.terms}</p>
          </section>
        )}
        <section className="rounded-2xl bg-white p-5 shadow-sm print:hidden">
          <p className="text-sm text-forest/70">Questions about this invoice? We're happy to help.</p>
          <ContactButtons site={site} invoice={data.invoiceNumber} className="mt-3" />
        </section>
      </div>
      <ActionBar data={data} />
    </Shell>
  )
}

/* ---------- helpers ---------- */

const API_ORIGIN = (import.meta.env.VITE_API_URL || '').replace(/\/api\/?$/, '')
const fileUrl = (u?: string | null) => (!u ? '' : u.startsWith('/uploads/') ? API_ORIGIN + u : u)
const money = (v?: number | null) => {
  const n = Number(v ?? 0)
  const paise = Math.round(n * 100) % 100 !== 0
  return '₹' + n.toLocaleString('en-IN', { minimumFractionDigits: paise ? 2 : 0, maximumFractionDigits: 2 })
}
const qty = (v?: number | null) => Number(v ?? 0).toLocaleString('en-IN', { maximumFractionDigits: 2 })
const date = (d?: string | null) =>
  d ? new Date(d).toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' }) : ''

const TYPE_LABEL: Record<string, string> = {
  ADVANCE: 'Advance invoice', PROGRESS: 'Progress invoice', FINAL: 'Final invoice', QUOTATION: 'Invoice',
}

/* ---------- Header ---------- */
function HeaderCard({ data }: { data: SharedInvoice }) {
  return (
    <section className="rounded-2xl bg-white p-5 shadow-sm sm:p-6 print:shadow-none">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0">
          <p className="text-xs uppercase tracking-widest text-forest/50">{TYPE_LABEL[data.invoiceType || ''] || 'Invoice'}</p>
          <h1 className="font-serif text-2xl font-semibold text-forest">{data.invoiceNumber}</h1>
          {data.customerName && (
            <p className="mt-1 text-sm text-forest/70">Billed to <span className="font-semibold text-forest">{data.customerName}</span></p>
          )}
          {data.customerAddress && <p className="mt-0.5 max-w-md whitespace-pre-line text-xs text-forest/55">{data.customerAddress}</p>}
          {data.customerGstin && <p className="mt-0.5 text-xs text-forest/55">GSTIN {data.customerGstin}</p>}
          <div className="mt-2 flex flex-wrap gap-x-4 gap-y-1 text-xs text-forest/55">
            {data.date && <span className="inline-flex items-center gap-1"><CalendarDays className="h-3.5 w-3.5" /> {date(data.date)}</span>}
            {data.dueDate && Number(data.balanceDue) > 0 && <span>Due {date(data.dueDate)}</span>}
            {data.quotationNumber && <span className="inline-flex items-center gap-1"><FileText className="h-3.5 w-3.5" /> Quotation {data.quotationNumber}</span>}
          </div>
        </div>
        <div className="text-right">
          <p className="text-xs uppercase tracking-widest text-forest/50">{Number(data.balanceDue) > 0 ? 'Balance due' : 'Total'}</p>
          <p className="text-2xl font-bold tabular-nums text-forest">{money(Number(data.balanceDue) > 0 ? data.balanceDue : data.totalAmount)}</p>
          {Number(data.balanceDue) > 0 && <p className="text-xs text-forest/50">of {money(data.totalAmount)}</p>}
        </div>
      </div>
    </section>
  )
}

/* ---------- Items ---------- */
function Items({ data }: { data: SharedInvoice }) {
  if (!data.items.length) return null
  return (
    <section className="overflow-hidden rounded-2xl bg-white shadow-sm print:shadow-none">
      <div className="hidden grid-cols-[minmax(0,1fr)_80px_110px_120px] gap-3 border-b border-forest/10 bg-forest/[0.03] px-5 py-2.5 text-[11px] font-semibold uppercase tracking-wider text-forest/50 sm:grid">
        <span>Item</span><span className="text-right">Qty</span><span className="text-right">Rate</span><span className="text-right">Amount</span>
      </div>
      <ul className="divide-y divide-forest/10">
        {data.items.map((it, i) => (
          <li key={i} className="grid grid-cols-[minmax(0,1fr)_auto] gap-x-3 gap-y-0.5 px-5 py-3 sm:grid-cols-[minmax(0,1fr)_80px_110px_120px] sm:items-baseline">
            <div className="min-w-0">
              <p className="text-sm font-medium text-forest">{it.description}</p>
              <p className="text-xs text-forest/50">
                {[it.hsnCode ? `HSN ${it.hsnCode}` : '', Number(it.gstRate) > 0 ? `GST ${Number(it.gstRate)}%` : '', it.notes || ''].filter(Boolean).join(' · ')}
              </p>
              <p className="text-xs text-forest/55 sm:hidden">{qty(it.quantity)} {it.unit || ''} × {money(it.unitPrice)}</p>
            </div>
            <span className="hidden text-right text-sm tabular-nums text-forest/70 sm:block">{qty(it.quantity)} {it.unit || ''}</span>
            <span className="hidden text-right text-sm tabular-nums text-forest/70 sm:block">{money(it.unitPrice)}</span>
            <span className="text-right text-sm font-semibold tabular-nums text-forest">{money(it.amount)}</span>
          </li>
        ))}
      </ul>
    </section>
  )
}

/* ---------- Totals, paid and balance ---------- */
function Summary({ data }: { data: SharedInvoice }) {
  const rows: [string, string][] = [['Subtotal', money(data.subTotal)]]
  if (Number(data.discountAmount) > 0) rows.push(['Discount', `– ${money(data.discountAmount)}`])
  const inc = data.taxInclusive ? ' (included)' : ''
  if (Number(data.igstAmount) > 0) rows.push([`IGST${inc}`, money(data.igstAmount)])
  else if (Number(data.cgstAmount) > 0 || Number(data.sgstAmount) > 0) {
    rows.push([`CGST${inc}`, money(data.cgstAmount)])
    rows.push([`SGST${inc}`, money(data.sgstAmount)])
  } else if (Number(data.gstAmount) > 0) rows.push([`GST${inc}`, money(data.gstAmount)])
  if (Number(data.roundOff) !== 0) rows.push(['Round off', money(data.roundOff)])
  if (Number(data.retentionAmount) > 0) rows.push(['Retention held', `– ${money(data.retentionAmount)}`])
  return (
    <section className="rounded-2xl bg-white p-5 shadow-sm sm:p-6 print:shadow-none">
      <div className="ml-auto max-w-sm space-y-1.5 text-sm">
        {rows.map(([l, v]) => (
          <div key={l} className="flex justify-between text-forest/70"><span>{l}</span><span className="tabular-nums">{v}</span></div>
        ))}
        <div className="flex justify-between border-t border-forest/10 pt-2 text-base font-semibold text-forest">
          <span>Total</span><span className="tabular-nums">{money(data.totalAmount)}</span>
        </div>
        <div className="flex justify-between text-emerald-700"><span>Paid</span><span className="tabular-nums">{money(data.amountPaid)}</span></div>
        <div className={`flex justify-between font-semibold ${Number(data.balanceDue) > 0 ? 'text-rose-700' : 'text-forest'}`}>
          <span>Balance due</span><span className="tabular-nums">{money(data.balanceDue)}</span>
        </div>
      </div>
    </section>
  )
}

/* ---------- Bottom bar: print / PDF ---------- */
function ActionBar({ data }: { data: SharedInvoice }) {
  const pdf = fileUrl(data.pdfUrl)
  const btn = 'inline-flex h-10 flex-1 items-center justify-center gap-2 rounded-full px-4 text-sm sm:flex-none'
  return (
    <div className="fixed inset-x-0 bottom-0 z-20 border-t border-forest/10 bg-white/95 backdrop-blur print:hidden">
      <div className="mx-auto flex max-w-4xl items-center gap-2 px-4 py-2.5">
        <span className="mr-auto hidden items-center gap-1.5 text-sm text-forest/70 sm:flex">
          <FileText className="h-4 w-4" /> {data.invoiceNumber} · <b className="tabular-nums text-forest">{money(data.totalAmount)}</b>
        </span>
        <button type="button" onClick={() => window.print()} className={`${btn} bg-forest font-semibold text-ivory`}>
          <Printer className="h-4 w-4" /> Print / Save PDF
        </button>
        {pdf && (
          <a href={pdf} target="_blank" rel="noopener noreferrer" className={`${btn} border border-forest/20 font-medium text-forest`}>
            <Download className="h-4 w-4" /> Download PDF
          </a>
        )}
      </div>
    </div>
  )
}

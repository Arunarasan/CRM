import { BaseInput } from '@/components/ui/input';
import { useEffect, useState } from 'react';
import { Dialog, DialogContent, DialogHeader, DialogTitle, DialogFooter } from '@/components/ui/dialog';
import { Button } from '@/components/ui/button';
import { Label } from '@/components/ui/label';
import { CheckCircle2, Package } from 'lucide-react';
import { employeeTaskApi } from '@/api/employeeTaskApi';
import ImageCaptureField from '@/components/ImageCaptureField';
import type { InstallOrderInfo } from '@/types/employeeTask';
import ProductPicker from '@/components/bundles/ProductPicker';
import { useT, rich } from '@/i18n';

const PAY_METHODS = ['CASH', 'UPI', 'CARD', 'BANK_TRANSFER'];

const inr = (n: number) => `₹${n.toLocaleString('en-IN', { maximumFractionDigits: 2 })}`;

/** The stitched orders this installation task installs — shown on the task so the installer knows when to go. */
export function InstallOrderCard({ info }: { info: InstallOrderInfo }) {
  const { t } = useT();
  const due = Number(info.balanceDue ?? 0);
  return (
    <div className="rounded-2xl border border-[#E4DECF] bg-white p-3.5">
      <div className="flex items-center gap-2 text-[13px] font-semibold text-[#2B302D]">
        <Package className="h-4 w-4 text-[#9B6B32]" /> {t('pw.is.orderToInstall')}{info.invoiceNumber ? t('pw.is.bill', { no: info.invoiceNumber }) : ''}
      </div>
      <ul className="mt-2 space-y-1.5">
        {info.orders.map((o) => (
          <li key={o.id} className="flex items-center gap-2 text-[13px]">
            <span className="font-mono font-bold text-[#2B302D]">{o.code}</span>
            <span className="text-[#8A8F86]">{t('pw.is.items', { n: o.itemCount })}</span>
            <span className={`ml-auto rounded-full px-2 py-0.5 text-[11px] font-medium ${
              o.status === 'COMPLETED' || o.status === 'DELIVERED' ? 'bg-[#E6F2EC] text-[#0A573B]' : 'bg-[#F3EFE6] text-[#7A6A4F]'}`}>
              {t(`pw.is.${o.status}`) === `pw.is.${o.status}` ? o.status : t(`pw.is.${o.status}`)}
            </span>
          </li>
        ))}
      </ul>
      <p className={`mt-2.5 rounded-lg px-2.5 py-2 text-[12px] ${info.installed ? 'bg-[#E6F2EC] text-[#0A573B]'
        : info.ready ? 'bg-[#E6F2EC] text-[#0A573B]' : 'bg-[#FFF6E5] text-[#8A5A12]'}`}>
        {info.installed ? t('pw.is.installedDone')
          : info.ready ? t('pw.is.readyTake')
          : t('pw.is.stillStitching')}
      </p>
      {!info.installed && (
        <p className="mt-1.5 text-[12px] text-[#4B524E]">
          {due > 0 ? <>{rich(t('pw.is.collectFrom', { amount: inr(due) }))}</> : t('pw.is.fullyPaid')}
        </p>
      )}
    </div>
  );
}

/**
 * Installer on site: tick the products fitted (all the ready ones by default), collect money, mark them
 * installed. The task closes with the last product, which needs the full balance (leaving money due
 * needs a manager).
 */
export default function MarkInstalledSheet({ taskId, info, open, onOpenChange, onDone }: {
  taskId: number; info: InstallOrderInfo; open: boolean; onOpenChange: (open: boolean) => void; onDone: () => void;
}) {
  const { t } = useT();
  const due = Number(info.balanceDue ?? 0);
  const items = info.items ?? [];
  const pending = items.filter((i) => !i.delivered);
  const [picked, setPicked] = useState<Set<number>>(new Set());
  const last = picked.size >= pending.length + (info.otherPendingOnBill ?? 0);
  const [amount, setAmount] = useState('');
  const [method, setMethod] = useState('CASH');
  const [to, setTo] = useState('');
  const [note, setNote] = useState('');
  const [photo, setPhoto] = useState('');
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    if (open) { setPicked(new Set((info.items ?? []).filter((i) => i.ready).map((i) => i.id))); setError(''); }
  }, [open, info]);
  useEffect(() => { if (open) setAmount(last && due > 0 ? String(due) : ''); }, [open, last, due]);

  const paying = Math.max(0, Number(amount) || 0);
  const left = Math.max(0, Math.round((due - paying) * 100) / 100);

  const save = async () => {
    setError('');
    if (paying > due + 0.001) { setError(t('pw.is.onlyDue', { amount: inr(due) })); return; }
    if (last && left > 0) { setError(t('pw.is.collectFull', { amount: inr(due) })); return; }
    setSaving(true);
    try {
      await employeeTaskApi.markInstalled(taskId, {
        itemIds: [...picked],
        payments: paying > 0 ? [{ method, amount: paying }] : [],
        deliveredTo: to.trim() || undefined,
        note: note.trim() || undefined,
        photoUrl: photo || undefined,
      });
      onOpenChange(false);
      onDone();
    } catch (e: any) {
      setError(e?.response?.data?.message || e?.message || t('pw.is.failed'));
    } finally {
      setSaving(false);
    }
  };

  const field = 'w-full rounded-xl border border-[#DDE2DE] bg-white px-3 py-2.5 text-sm outline-none focus:border-[#0A573B]';
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-sm max-h-[90dvh] overflow-y-auto">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2 text-[#0A573B]">
            <CheckCircle2 className="h-5 w-5" /> {t('pw.is.markInstalled')}
          </DialogTitle>
        </DialogHeader>
        <div className="flex flex-col gap-4">
          <div>
            <p className="text-[13px] text-[#4B524E]">{info.orders.map((o) => o.code).join(', ')}</p>
            <ProductPicker picked={picked} onChange={setPicked} allowUnready={false}
              text={{ selectAll: t('pw.gd.selectAll'), ready: t('pw.gd.ready'), notReady: t('pw.gd.notReady'), delivered: t('pw.is.DELIVERED') }}
              items={items.map((i) => ({
                id: i.id, label: i.description, sub: `${i.orderCode} · × ${Number(i.quantity)}${i.unit ? ` ${i.unit}` : ''}`,
                ready: i.ready, delivered: i.delivered,
              }))} />
            {!last && due > 0 && <p className="mt-1 text-[12px] text-[#6B726E]">{t('pw.gd.payLater')}</p>}
          </div>
          {due > 0 ? (
            <div className="rounded-xl border border-[#F0DDB4] bg-[#FFF8EA] p-3">
              <div className="flex items-baseline justify-between">
                <span className="text-[13px] font-medium text-[#8A5A12]">{t('pw.is.balanceDue')}</span>
                <span className="text-lg font-black text-[#8A5A12]">{inr(due)}</span>
              </div>
              <Label className="mt-2 block">{t('pw.is.collectedNow')}</Label>
              <div className="relative mt-1.5">
                <span className="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-sm text-[#8A8F86]">₹</span>
                <BaseInput type="number" inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} className={`${field} pl-7`} />
              </div>
              <div className="mt-2 flex flex-wrap gap-1.5">
                {PAY_METHODS.map((m) => (
                  <button key={m} type="button" onClick={() => setMethod(m)}
                    className={`rounded-lg border px-3 py-1.5 text-xs font-medium ${method === m ? 'border-[#0A573B] bg-[#0A573B] text-white' : 'border-[#DDE2DE] bg-white text-[#4B524E]'}`}>
                    {t(`pw.is.method.${m}`)}
                  </button>
                ))}
              </div>
            </div>
          ) : (
            <p className="rounded-xl bg-[#E6F2EC] px-3 py-2 text-[13px] font-medium text-[#0A573B]">{t('pw.is.paidFull')}</p>
          )}
          <div>
            <Label>{t('pw.is.installedFor')}</Label>
            <BaseInput value={to} onChange={(e) => setTo(e.target.value)} className={`${field} mt-1.5`} placeholder={t('pw.is.customerName')} />
          </div>
          <div>
            <Label>{t('pw.is.noteOpt')}</Label>
            <BaseInput value={note} onChange={(e) => setNote(e.target.value)} className={`${field} mt-1.5`} placeholder={t('pw.is.anyNote')} />
          </div>
          <ImageCaptureField module="BUNDLE" value={photo} onChange={(r) => setPhoto(r.url)} label={t('pw.is.photoOpt')} allowEdit />
          {error && <p className="rounded-md bg-destructive/15 p-2 text-xs text-destructive">{error}</p>}
        </div>
        <DialogFooter className="gap-2">
          <Button variant="outline" onClick={() => onOpenChange(false)} disabled={saving} className="flex-1 border-[#D7DED8]">{t('pw.cancel')}</Button>
          <Button onClick={save} disabled={saving || picked.size === 0} className="flex-1 bg-[#0A573B] text-white hover:bg-[#06452F]">
            {saving ? t('pw.prog.saving') : paying > 0 ? t('pw.is.collectFinish', { amount: inr(paying) }) : t('pw.is.markInstalled')}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

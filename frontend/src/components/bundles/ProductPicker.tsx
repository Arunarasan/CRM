import { BaseInput } from '@/components/ui/input';

export interface PickItem {
  id: number;
  label: string;
  sub?: string;
  /** Made and still in the shop. */
  ready: boolean;
  delivered: boolean;
}

/**
 * Tick which products go out now. Delivered ones show ticked off and locked; products that are not
 * ready can be ticked only when {@code allowUnready}.
 */
export default function ProductPicker({ items, picked, onChange, allowUnready, text }: {
  items: PickItem[];
  picked: Set<number>;
  onChange: (next: Set<number>) => void;
  allowUnready: boolean;
  text: { selectAll: string; ready: string; notReady: string; delivered: string };
}) {
  const selectable = items.filter((i) => !i.delivered && (i.ready || allowUnready));
  const all = selectable.length > 0 && selectable.every((i) => picked.has(i.id));

  const toggle = (id: number) => {
    const n = new Set(picked);
    if (n.has(id)) n.delete(id); else n.add(id);
    onChange(n);
  };
  const toggleAll = () => {
    const n = new Set(picked);
    selectable.forEach((i) => (all ? n.delete(i.id) : n.add(i.id)));
    onChange(n);
  };

  return (
    <div className="text-[13px]">
      {selectable.length > 1 && (
        <label className="flex cursor-pointer items-center gap-2.5 py-1.5 font-semibold">
          <BaseInput type="checkbox" className="h-4 w-4 shrink-0" checked={all} onChange={toggleAll} />
          {text.selectAll}
        </label>
      )}
      <ul className="divide-y">
        {items.map((i) => {
          const locked = i.delivered || (!i.ready && !allowUnready);
          return (
            <li key={i.id}>
              <label className={`flex items-center gap-2.5 py-2 ${locked ? 'opacity-55' : 'cursor-pointer'}`}>
                <BaseInput type="checkbox" className="h-4 w-4 shrink-0" disabled={locked}
                  checked={!i.delivered && picked.has(i.id)} onChange={() => toggle(i.id)} />
                <span className="min-w-0 flex-1">
                  <span className={`block truncate ${i.delivered ? 'line-through' : ''}`}>{i.label}</span>
                  {i.sub && <span className="block text-[11px] text-slate-500">{i.sub}</span>}
                </span>
                <span className={`shrink-0 rounded-full px-2 py-0.5 text-[11px] font-medium ${
                  i.delivered ? 'bg-slate-100 text-slate-600' : i.ready ? 'bg-emerald-100 text-emerald-700' : 'bg-amber-100 text-amber-800'}`}>
                  {i.delivered ? text.delivered : i.ready ? text.ready : text.notReady}
                </span>
              </label>
            </li>
          );
        })}
      </ul>
    </div>
  );
}

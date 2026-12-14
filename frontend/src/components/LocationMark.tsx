import { Link2, MapPin, MapPinOff, Type } from 'lucide-react';
import { useT } from '@/i18n';
import { leadLocation, type LocationFields } from '@/lib/leadLocation';

const STYLE = {
  pin: { icon: MapPin, cls: 'bg-emerald-100 text-emerald-800', key: 'pw.loc.pin', label: 'GPS pin' },
  link: { icon: Link2, cls: 'bg-sky-100 text-sky-800', key: 'pw.loc.link', label: 'Map link' },
  address: { icon: Type, cls: 'bg-amber-100 text-amber-800', key: 'pw.loc.address', label: 'Address only' },
  none: { icon: MapPinOff, cls: 'bg-slate-100 text-slate-600', key: 'pw.loc.none', label: 'No location' },
} as const;

/** Small badge saying what "Navigate" will open for this lead. */
export function LocationMark({ lead, detail, className = '' }: { lead: LocationFields; detail?: string; className?: string }) {
  const { t } = useT();
  const s = STYLE[leadLocation(lead).kind];
  const Icon = s.icon;
  const text = t(s.key);
  return (
    <span className={`inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-full px-2 py-0.5 text-[11px] font-semibold ${s.cls} ${className}`}>
      <Icon className="h-3 w-3" /> {text === s.key ? s.label : text}
      {detail && <span className="font-normal opacity-80">· {detail}</span>}
    </span>
  );
}

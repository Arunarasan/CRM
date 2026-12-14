/** One rule for how a lead's navigation is set, used by every screen that shows or opens it. */
export type LocationKind = 'pin' | 'link' | 'address' | 'none';

const COORDS = /(-?\d{1,2}\.\d+)\s*,\s*(-?\d{1,3}\.\d+)/;

export interface LocationFields {
  googleMapLocation?: string | null;
  siteAddress?: string | null;
  address?: string | null;
  city?: string | null;
  district?: string | null;
  state?: string | null;
  pincode?: string | null;
}

export function leadLocation(lead: LocationFields | null | undefined): { kind: LocationKind; href: string | null } {
  const saved = (lead?.googleMapLocation || '').trim();
  const m = saved.match(COORDS);
  if (m) return { kind: 'pin', href: `https://www.google.com/maps/dir/?api=1&destination=${m[1]},${m[2]}` };
  if (/^https?:\/\//i.test(saved)) return { kind: 'link', href: saved };
  const text = [lead?.siteAddress || lead?.address, lead?.city, lead?.district, lead?.state, lead?.pincode]
    .map((p) => (p || '').trim()).filter(Boolean).join(', ') || saved;
  return text
    ? { kind: 'address', href: `https://www.google.com/maps/search/?api=1&query=${encodeURIComponent(text)}` }
    : { kind: 'none', href: null };
}

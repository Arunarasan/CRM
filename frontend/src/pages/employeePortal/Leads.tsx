import { BaseInput } from '@/components/ui/input';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Plus, X, Phone, MapPin, Star, Search, Sparkles, CheckCircle2, TrendingUp,
  ChevronRight, CalendarClock, SlidersHorizontal, Layers,
} from 'lucide-react';
import { useNavigate } from 'react-router-dom';
import api from '@/lib/api';
import { useT, dateLocale } from '@/i18n';
import { employeePortalApi } from '@/api/employeePortalApi';
import { LeadSummary } from '@/types/employeePortal';
import { PortalHeader, StatusPill, EmptyState, inr } from './_shared';
import LeadFormDialog from '@/pages/leads/LeadFormDialog';
import { ENQUIRY_TYPES, formatTime } from '@/pages/leads/constants';
import { CATEGORY_GROUPS, EnquiryTag, categoryGroupOf, enquiryDetails, enquiryTypeOf, splitList } from '@/pages/leads/enquiry';
import { LocationMark } from '@/components/LocationMark';
import { leadLocation } from '@/lib/leadLocation';

type CatalogCategory = { id: number; name: string; slug: string };
type CatalogProduct = { id: number; name: string; slug: string; categorySlug?: string };
type CatalogService = { id: number; title: string; slug: string };

// Enquiry filters for the lead list — same four as the admin Leads page, applied client-side.
type EnquiryFilters = { enquiryType: string; category: string; product: string; service: string };
const NO_ENQUIRY_FILTERS: EnquiryFilters = { enquiryType: '', category: '', product: '', service: '' };
const filterSelect = 'h-9 w-full min-w-0 rounded-lg border bg-background px-2 text-xs';
const listHas = (v: string | null | undefined, name: string) =>
  splitList(v).some((x) => x.toLowerCase() === name.toLowerCase());


// ---- time-frame partitions for the entry / conversion stats ----
type PeriodKey = 'TODAY' | 'WEEK' | 'MONTH' | 'ALL';
const PERIODS: { key: PeriodKey; label: string }[] = [
  { key: 'TODAY', label: 'Today' }, { key: 'WEEK', label: 'Week' },
  { key: 'MONTH', label: 'Month' }, { key: 'ALL', label: 'All' },
];
function periodStart(key: PeriodKey): number {
  const now = new Date();
  if (key === 'ALL') return 0;
  if (key === 'TODAY') return new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  if (key === 'MONTH') return new Date(now.getFullYear(), now.getMonth(), 1).getTime();
  const day = now.getDay(); const monday = new Date(now); monday.setDate(now.getDate() - ((day + 6) % 7));
  return new Date(monday.getFullYear(), monday.getMonth(), monday.getDate()).getTime();
}

// ---- status filter chips ----
type StatusKey = 'ALL' | 'New' | 'Contacted' | 'Interested' | 'Converted' | 'Lost';
const STATUS_CHIPS: StatusKey[] = ['ALL', 'New', 'Contacted', 'Interested', 'Converted', 'Lost'];
const isConverted = (l: LeadSummary) => l.isConverted === true;
const isLost = (l: LeadSummary) => (l.status || '').toLowerCase().includes('lost');
function matchesStatus(l: LeadSummary, s: StatusKey) {
  if (s === 'ALL') return true;
  if (s === 'Converted') return isConverted(l);
  if (s === 'Lost') return isLost(l);
  return (l.status || '').toLowerCase() === s.toLowerCase();
}

const AVATAR_COLORS = ['bg-emerald-100 text-emerald-700', 'bg-violet-100 text-violet-700', 'bg-amber-100 text-amber-700', 'bg-sky-100 text-sky-700', 'bg-rose-100 text-rose-700', 'bg-teal-100 text-teal-700'];
const avatarColor = (s: string) => AVATAR_COLORS[[...s].reduce((a, c) => a + c.charCodeAt(0), 0) % AVATAR_COLORS.length];
const initials = (s: string) => s.trim().split(/\s+/).slice(0, 2).map((w) => w[0]?.toUpperCase() || '').join('') || '?';
const tempDot: Record<string, string> = { hot: 'bg-rose-500', warm: 'bg-amber-500', cold: 'bg-sky-500' };

export default function Leads() {
  const { t, lang } = useT();
  const navigate = useNavigate();
  const loc = dateLocale(lang);
  const fmtDate = (s?: string | null) => (s ? new Date(s).toLocaleDateString(loc, { day: 'numeric', month: 'short' }) : null);
  const [list, setList] = useState<LeadSummary[]>([]);
  const [open, setOpen] = useState(false);
  const [categories, setCategories] = useState<CatalogCategory[]>([]);
  const [products, setProducts] = useState<CatalogProduct[]>([]);
  const [services, setServices] = useState<CatalogService[]>([]);
  // redesign state
  const [period, setPeriod] = useState<PeriodKey>('MONTH');
  const [statusFilter, setStatusFilter] = useState<StatusKey>('ALL');
  const [search, setSearch] = useState('');
  const [showSearch, setShowSearch] = useState(false);
  const [enq, setEnq] = useState<EnquiryFilters>(NO_ENQUIRY_FILTERS);
  const [showFilters, setShowFilters] = useState(false);
  const [catGroup, setCatGroup] = useState('');
  const [noPin, setNoPin] = useState(false);
  // "All leads" is paged and filtered on the server; "My leads" stays filtered here.
  const [scope, setScope] = useState<'MINE' | 'ALL'>('MINE');
  const [all, setAll] = useState<LeadSummary[]>([]);
  const [allTotal, setAllTotal] = useState(0);
  const [hasMore, setHasMore] = useState(false);
  const [page, setPage] = useState(0);
  const request = useRef(0);

  const load = useCallback(() => {
    employeePortalApi.leads().then(setList).catch(() => {});
  }, []);
  useEffect(() => { load(); }, [load]);

  // Requirement category + product come from the website catalog (same list the public site shows).
  // Loaded up front because the list filters use it too.
  useEffect(() => {
    if (categories.length) return;
    api.get('/public/categories').then((res) => setCategories(res.data || [])).catch(() => {});
    api.get('/public/products').then((res) => setProducts(res.data || [])).catch(() => {});
    api.get('/public/services').then((res) => setServices(res.data || [])).catch(() => {});
  }, [categories.length]);

  // Leads within the selected time frame drive both the stats and the list below.
  const periodLeads = useMemo(() => {
    const start = periodStart(period);
    return list.filter((l) => (l.createdAt ? new Date(l.createdAt).getTime() >= start : period === 'ALL'));
  }, [list, period]);

  const stats = useMemo(() => {
    const entered = periodLeads.length;
    const converted = periodLeads.filter(isConverted).length;
    const lost = periodLeads.filter(isLost).length;
    const rate = entered ? Math.round((converted / entered) * 1000) / 10 : 0;
    return { entered, converted, lost, rate };
  }, [periodLeads]);

  const filtered_ = useMemo(() => {
    const q = search.trim().toLowerCase();
    return periodLeads
      .filter((l) => matchesStatus(l, statusFilter))
      .filter((l) => !noPin || leadLocation(l).kind !== 'pin')
      .filter((l) => !catGroup || categoryGroupOf(l.requirementCategory) === catGroup)
      .filter((l) => !enq.enquiryType || enquiryTypeOf(l as any) === enq.enquiryType)
      .filter((l) => !enq.category || listHas(l.requirementCategory, enq.category))
      .filter((l) => !enq.product || listHas(l.requirementProduct, enq.product))
      .filter((l) => !enq.service || listHas(l.requirementService, enq.service))
      .filter((l) => !q || [l.name, l.leadNumber, l.mobileNumber, l.alternateMobile, l.city].some((v) => (v || '').toLowerCase().includes(q)));
  }, [periodLeads, statusFilter, search, enq, catGroup, noPin]);

  const loadAll = useCallback((pageNo: number) => {
    const id = ++request.current;
    const names = categories.map((c) => c.name);
    const inGroup = names.filter((n) => categoryGroupOf(n) === catGroup);
    employeePortalApi.allLeads({
      page: pageNo,
      noGpsPin: noPin ? 'true' : undefined,
      search: search.trim() || undefined,
      status: statusFilter === 'ALL' ? undefined : statusFilter,
      enquiryType: enq.enquiryType || undefined,
      category: enq.category || undefined,
      product: enq.product || undefined,
      service: enq.service || undefined,
      from: period === 'ALL' ? undefined : new Date(periodStart(period)).toLocaleDateString('en-CA'),
      categoryIn: catGroup && catGroup !== 'OTHERS' ? inGroup.join(',') || '__none__' : undefined,
      categoryNotIn: catGroup === 'OTHERS' ? names.filter((n) => categoryGroupOf(n) !== 'OTHERS').join(',') : undefined,
    }).then((r) => {
      if (id !== request.current) return; // a newer filter change has replaced this request
      setAll((prev) => (pageNo === 0 ? r.items : [...prev, ...r.items]));
      setAllTotal(r.total); setHasMore(r.hasMore); setPage(pageNo);
    }).catch(() => {});
  }, [categories, catGroup, search, statusFilter, enq, period, noPin]);

  useEffect(() => {
    if (scope !== 'ALL') return;
    const timer = setTimeout(() => loadAll(0), 300);
    return () => clearTimeout(timer);
  }, [scope, loadAll]);

  const switchScope = (next: 'MINE' | 'ALL') => {
    setScope(next);
    setStatusFilter('ALL');
    setPeriod(next === 'ALL' ? 'ALL' : 'MONTH');
  };

  const shown = scope === 'ALL' ? all : filtered_;

  const groupCounts = useMemo(() => {
    const out: Record<string, number> = {};
    periodLeads.forEach((l) => { const g = categoryGroupOf(l.requirementCategory); out[g] = (out[g] || 0) + 1; });
    return out;
  }, [periodLeads]);

  const enqCount = Object.values(enq).filter(Boolean).length;
  const enqCategory = categories.find((c) => c.name === enq.category);
  const enqProducts = products.filter((p) => !enqCategory || p.categorySlug === enqCategory.slug);
  // Switching category drops a product that isn't in it, so the filters never contradict.
  const setEnqCategory = (value: string) => setEnq((f) => {
    const cat = categories.find((c) => c.name === value);
    const keep = !cat || products.some((p) => p.name === f.product && p.categorySlug === cat.slug);
    return { ...f, category: value, product: keep ? f.product : '' };
  });

  const createLead = async (body: any) => {
    await employeePortalApi.createLead(body);
    setOpen(false);
    load();
  };

  // Tiles double as quick filters: Entered → all, Converted / Rate → converted only.
  const STAT_TILES: { id: string; icon: typeof Sparkles; label: string; value: React.ReactNode; tone: string; filter: StatusKey; ring: string }[] = [
    { id: 'ENTERED', icon: Sparkles, label: t('pw.leads.entered'), value: stats.entered, tone: 'text-sky-600 bg-sky-100', filter: 'ALL', ring: 'ring-sky-500' },
    { id: 'CONVERTED', icon: CheckCircle2, label: t('pw.leads.converted'), value: stats.converted, tone: 'text-emerald-600 bg-emerald-100', filter: 'Converted', ring: 'ring-emerald-500' },
    { id: 'RATE', icon: TrendingUp, label: t('pw.leads.rate'), value: `${stats.rate}%`, tone: 'text-primary bg-primary/10', filter: 'Converted', ring: 'ring-primary' },
  ];

  return (
    <div className="flex flex-col">
      <PortalHeader
        title={t('pw.leads.title')}
        action={
          <button onClick={() => setOpen(true)} className="flex h-9 items-center gap-1 rounded-full bg-primary px-3 text-xs font-semibold text-primary-foreground active:scale-95">
            <Plus className="h-4 w-4" /> {t('pw.leads.add')}
          </button>
        }
      />

      <div className="mx-3 my-3 flex flex-col gap-3">
        <div className="flex gap-1.5 rounded-2xl border bg-card p-1.5 shadow-sm">
          {(['MINE', 'ALL'] as const).map((s) => (
            <button key={s} type="button" onClick={() => switchScope(s)} aria-pressed={scope === s}
              className={`flex-1 rounded-xl py-2 text-sm font-semibold ${scope === s ? 'bg-primary text-primary-foreground' : 'text-muted-foreground'}`}>
              {t(s === 'MINE' ? 'pw.leads.mine' : 'pw.leads.all')}
            </button>
          ))}
        </div>

        {/* Time-frame partition + entry / conversion stats */}
        <div className="rounded-2xl border bg-card p-3 shadow-sm">
          <div className="mb-2.5 flex gap-1.5">
            {PERIODS.map((p) => (
              <button key={p.key} type="button" onClick={() => setPeriod(p.key)}
                className={`flex-1 rounded-lg px-2 py-1.5 text-xs font-semibold transition-colors ${period === p.key ? 'bg-primary text-primary-foreground' : 'bg-muted text-muted-foreground'}`}>
                {t(`pw.leads.period.${p.key}`)}
              </button>
            ))}
          </div>
          <div className="grid grid-cols-3 gap-2">
            {STAT_TILES.map((s) => {
              const active = s.id === 'ENTERED' ? statusFilter === 'ALL' : s.id === 'CONVERTED' && statusFilter === 'Converted';
              return (
                <button key={s.label} type="button" onClick={() => setStatusFilter(s.filter)}
                  className={`flex flex-col items-center gap-1 rounded-xl bg-muted/30 py-2.5 transition active:scale-95 ${active ? `ring-2 ${s.ring}` : ''}`}>
                  <span className={`flex h-7 w-7 items-center justify-center rounded-lg ${s.tone}`}><s.icon size={14} /></span>
                  <span className="text-lg font-bold leading-none">{s.value}</span>
                  <span className="text-[10.5px] font-medium text-muted-foreground">{s.label}</span>
                </button>
              );
            })}
          </div>
        </div>

        {/* Main product category cards — tap to filter, tap again to clear */}
        <div className="grid grid-cols-3 gap-2">
          <button type="button" onClick={() => setCatGroup('')} aria-pressed={!catGroup}
            className={`col-span-3 flex items-center gap-2 rounded-xl border bg-card p-2 text-left shadow-sm ${!catGroup ? 'ring-2 ring-primary' : ''}`}>
            <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg bg-primary/10 text-primary"><Layers className="h-3.5 w-3.5" /></span>
            {scope === 'MINE' && <span className="text-base font-bold leading-none">{periodLeads.length}</span>}
            <span className="truncate text-[11px] font-medium text-muted-foreground">{t('pw.leads.group.ALL')}</span>
          </button>
          {CATEGORY_GROUPS.map((g) => {
            const active = catGroup === g.key;
            return (
              <button key={g.key} type="button" onClick={() => setCatGroup(active ? '' : g.key)} aria-pressed={active}
                className={`flex items-center gap-2 rounded-xl border bg-card p-2 text-left shadow-sm ${active ? 'ring-2 ring-primary' : ''}`}>
                <span className={`flex h-7 w-7 shrink-0 items-center justify-center rounded-lg ${g.tone}`}><g.icon className="h-3.5 w-3.5" /></span>
                <span className="min-w-0">
                  {scope === 'MINE' && <span className="block text-base font-bold leading-none">{groupCounts[g.key] ?? 0}</span>}
                  <span className="block truncate text-[10px] font-medium text-muted-foreground">{t(`pw.leads.group.${g.key}`)}</span>
                </span>
              </button>
            );
          })}
        </div>

        {/* Search + status filter chips */}
        <div className="flex flex-col gap-2">
          <div className="flex items-center gap-2">
            <div className="flex flex-1 items-center gap-2 rounded-xl border bg-card px-3 py-2 shadow-sm">
              <Search className="h-4 w-4 shrink-0 text-muted-foreground" />
              <BaseInput value={search} onFocus={() => setShowSearch(true)} onChange={(e) => setSearch(e.target.value)}
                placeholder={t('pw.leads.searchPh')} className="w-full bg-transparent text-sm outline-none" />
              {(search || showSearch) && (
                <button onClick={() => { setSearch(''); setShowSearch(false); }} aria-label={t('pw.leads.clear')}><X className="h-4 w-4 text-muted-foreground" /></button>
              )}
            </div>
            <button type="button" onClick={() => setShowFilters((v) => !v)} aria-label={t('pw.leads.filters')}
              className={`relative flex h-10 w-10 shrink-0 items-center justify-center rounded-xl border shadow-sm ${showFilters || enqCount ? 'bg-primary text-primary-foreground border-primary' : 'bg-card text-muted-foreground'}`}>
              <SlidersHorizontal className="h-4 w-4" />
              {enqCount > 0 && (
                <span className="absolute -right-1 -top-1 rounded-full bg-amber-500 px-1.5 text-[10px] font-bold text-white">{enqCount}</span>
              )}
            </button>
          </div>
          {showFilters && (
            <div className="flex flex-col gap-2 rounded-xl border bg-card p-3 shadow-sm">
              <div className="flex flex-wrap gap-1.5">
                {[{ value: '', label: 'All' }, ...ENQUIRY_TYPES].map((et) => (
                  <button key={et.value} type="button" onClick={() => setEnq((f) => ({ ...f, enquiryType: et.value }))}
                    className={`rounded-full px-3 py-1 text-xs font-semibold ${enq.enquiryType === et.value ? 'bg-primary text-primary-foreground' : 'bg-muted text-muted-foreground'}`}>
                    {et.value ? t(`pw.enquiry.${et.value}`) : t('pw.all')}
                  </button>
                ))}
              </div>
              <div className="grid grid-cols-2 gap-2">
                <select className={filterSelect} value={enq.category} onChange={(e) => setEnqCategory(e.target.value)}>
                  <option value="">{t('pw.leads.allCategories')}</option>
                  {categories.map((c) => <option key={c.id} value={c.name}>{c.name}</option>)}
                </select>
                <select className={filterSelect} value={enq.product} onChange={(e) => setEnq((f) => ({ ...f, product: e.target.value }))}>
                  <option value="">{t('pw.leads.allProducts')}</option>
                  {enqProducts.map((p) => <option key={p.id} value={p.name}>{p.name}</option>)}
                </select>
                <select className={`${filterSelect} col-span-2`} value={enq.service} onChange={(e) => setEnq((f) => ({ ...f, service: e.target.value }))}>
                  <option value="">{t('pw.leads.allServices')}</option>
                  {services.map((sv) => <option key={sv.id} value={sv.title}>{sv.title}</option>)}
                </select>
              </div>
              {enqCount > 0 && (
                <button type="button" onClick={() => setEnq(NO_ENQUIRY_FILTERS)} className="self-end text-xs font-semibold text-primary">
                  {t('pw.leads.clearFilters')}
                </button>
              )}
            </div>
          )}
          <div className="-mx-3 flex gap-1.5 overflow-x-auto px-3 pb-0.5">
            <button type="button" onClick={() => setNoPin((v) => !v)} aria-pressed={noPin}
              className={`flex shrink-0 items-center gap-1 rounded-full px-3 py-1 text-xs font-semibold transition-colors ${noPin ? 'bg-amber-600 text-white' : 'bg-card text-muted-foreground shadow-sm'}`}>
              <MapPin className="h-3 w-3" /> {t('pw.loc.noPin')}
            </button>
            {STATUS_CHIPS.map((s) => {
              const count = s === 'ALL' ? periodLeads.length : periodLeads.filter((l) => matchesStatus(l, s)).length;
              return (
                <button key={s} type="button" onClick={() => setStatusFilter(s)}
                  className={`flex shrink-0 items-center gap-1 rounded-full px-3 py-1 text-xs font-semibold transition-colors ${statusFilter === s ? 'bg-primary text-primary-foreground' : 'bg-card text-muted-foreground shadow-sm'}`}>
                  {t(`pw.leads.st.${s}`)}
                  {scope === 'MINE' && count > 0 && <span className={`rounded-full px-1.5 text-[10px] ${statusFilter === s ? 'bg-white/25' : 'bg-muted text-muted-foreground'}`}>{count}</span>}
                </button>
              );
            })}
          </div>
        </div>

        {/* Lead cards */}
        {scope === 'ALL' && <p className="text-[11px] font-medium text-muted-foreground">{t('pw.leads.total', { n: allTotal })}</p>}
        {shown.length === 0 ? (
          <div className="rounded-xl border bg-card shadow-sm"><EmptyState message={list.length === 0 ? t('pw.leads.emptyNone') : t('pw.leads.emptyFilter')} /></div>
        ) : (
          <div className="grid grid-cols-1 gap-2 md:grid-cols-2 md:items-start [&>*]:min-w-0 md:[&>*:only-child]:col-span-2">
            {shown.map((l) => {
              const temp = (l.leadTemperature || '').toLowerCase();
              const products = (l.requirementProduct || '').split(',').map((s) => s.trim()).filter(Boolean);
              return (
                <button key={l.id} onClick={() => navigate(`/leads/${l.id}`)}
                  className="w-full rounded-2xl border bg-card p-3 text-left shadow-sm transition active:scale-[0.99]">
                  <div className="flex items-start gap-3">
                    <span className={`flex h-10 w-10 shrink-0 items-center justify-center rounded-full text-sm font-bold ${avatarColor(l.name)}`}>
                      {initials(l.name)}
                    </span>
                    <div className="min-w-0 flex-1">
                      <div className="flex items-center gap-2">
                        <p className="min-w-0 flex-1 truncate text-sm font-semibold">{l.name}</p>
                        <StatusPill status={isConverted(l) ? 'CONVERTED' : (l.status || 'NEW').toUpperCase()} />
                      </div>
                      <div className="mt-0.5 flex items-center gap-2 text-[11px] text-muted-foreground">
                        <span>{l.leadNumber}</span>
                        {temp && tempDot[temp] && (
                          <span className="flex items-center gap-1"><span className={`h-1.5 w-1.5 rounded-full ${tempDot[temp]}`} />{t(`pw.leads.temp.${temp}`)}</span>
                        )}
                        {l.rating ? (
                          <span className="flex items-center gap-0.5 text-amber-500">{Array.from({ length: l.rating }).map((_, i) => <Star key={i} className="h-3 w-3 fill-current" />)}</span>
                        ) : null}
                      </div>
                      <div className="mt-1.5 flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-muted-foreground">
                        {l.mobileNumber && <span className="flex items-center gap-1"><Phone className="h-3 w-3" />{l.mobileNumber}</span>}
                        {l.city && <span className="flex items-center gap-1"><MapPin className="h-3 w-3" />{l.city}</span>}
                        <LocationMark lead={l} />
                        <EnquiryTag type={enquiryTypeOf(l as any)} className="text-[10px]" />
                        {enquiryDetails(l as any).map((d) => <span key={d} className="rounded-full bg-violet-100 px-2 py-0.5 text-[10.5px] font-medium text-violet-700">{d}</span>)}
                        {l.requirementCategory && <span className="rounded-full bg-muted px-2 py-0.5 text-[10.5px] font-medium text-foreground/70">{l.requirementCategory}</span>}
                        {l.estimatedBudget != null && <span className="font-semibold text-foreground">{inr(l.estimatedBudget)}</span>}
                      </div>
                      {scope === 'ALL' && l.ownerName && <p className="mt-1 text-[11px] text-muted-foreground">{t('pw.leads.owner')}: {l.ownerName}</p>}
                      {products.length > 0 && <p className="mt-1 truncate text-[11.5px] text-muted-foreground">{products.join(' · ')}</p>}
                      {fmtDate(l.nextFollowUpDate) && (
                        <p className="mt-1 flex items-center gap-1 text-[11px] font-medium text-amber-600"><CalendarClock className="h-3 w-3" /> {t('pw.leads.followUp', { date: fmtDate(l.nextFollowUpDate) ?? '' })}{formatTime(l.nextFollowUpTime) && `, ${formatTime(l.nextFollowUpTime)}`}</p>
                      )}
                    </div>
                    <ChevronRight className="mt-2 h-4 w-4 shrink-0 text-muted-foreground/50" />
                  </div>
                </button>
              );
            })}
          </div>
        )}
      </div>

      {scope === 'ALL' && hasMore && (
        <button type="button" onClick={() => loadAll(page + 1)} className="mx-3 mb-4 rounded-xl border bg-card py-2.5 text-sm font-semibold text-primary">
          {t('pw.leads.more')}
        </button>
      )}

      <LeadFormDialog open={open} onOpenChange={setOpen} onSubmit={createLead} submitLabel="Create Lead" />
    </div>
  );
}

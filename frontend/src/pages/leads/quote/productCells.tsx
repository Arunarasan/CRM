import { useEffect, useMemo, useRef, useState } from "react";
import { Camera, Crop, ImageIcon, ImagePlus, Loader2, Plus, Trash2, X } from "lucide-react";
import api from "@/lib/api";
import { resolveFileUrl, uploadFile } from "@/lib/uploadFile";
import { compressImageFile } from "@/lib/imageProcessing";
import { inventoryApi } from "@/api/inventoryApi";
import ImageEditor from "@/components/ImageEditor";
import { toast } from "@/components/ui/toast";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { DropdownMenu, DropdownMenuContent, DropdownMenuTrigger } from "@/components/ui/dropdown-menu";
import type { InventoryCategory, Product, ProductColor } from "@/types/inventory";
import { NumCell } from "./cells";
import { unitDef } from "@/lib/units";

// Building blocks for the Category → Product quote sheet: the category picker, the catalogue product
// picker, and the per-line photo / colour / discount cells.

const inr = (v?: number | null) =>
  "₹" + Number(v ?? 0).toLocaleString("en-IN", { maximumFractionDigits: 2 });

const norm = (s?: string | null) => (s ?? "").trim().toLowerCase();

// ---------------------------------------------------------------------------
// Catalogue data
// ---------------------------------------------------------------------------

let categoriesCache: Promise<InventoryCategory[]> | null = null;

/** Saved inventory categories (loaded once per page visit) + a name → category lookup. */
export function useCategories() {
  const [list, setList] = useState<InventoryCategory[]>([]);
  useEffect(() => {
    categoriesCache ??= inventoryApi.getCategories().catch(() => { categoriesCache = null; return []; });
    let alive = true;
    categoriesCache.then((c) => alive && setList(c));
    return () => { alive = false; };
  }, []);
  const byName = useMemo(() => {
    const m = new Map<string, InventoryCategory>();
    list.forEach((c) => m.set(norm(c.name), c));
    return m;
  }, [list]);
  const add = (c: InventoryCategory) => {
    setList((l) => {
      const next = [...l, c];
      categoriesCache = Promise.resolve(next);   // other quotes opened later see it too
      return next;
    });
  };
  return { list, byName, add };
}

// ---------------------------------------------------------------------------
// Website catalogue (the public site's categories & products) — offered next to inventory
// ---------------------------------------------------------------------------

export type WebsiteProduct = {
  id: number; name: string; slug: string; sku?: string | null; categorySlug?: string | null;
  shortDescription?: string | null; image?: string | null;
  specifications?: { label: string; value: string }[] | null;
};
export type WebsiteCategory = { id: number; name: string; slug: string };

let websiteCache: Promise<{ categories: WebsiteCategory[]; products: WebsiteProduct[] }> | null = null;
function loadWebsiteCatalog() {
  websiteCache ??= Promise.all([
    // The api client already unwraps { success, data } responses.
    api.get("/public/categories").then((r) => (Array.isArray(r.data) ? r.data : r.data?.data ?? []) as WebsiteCategory[]),
    api.get("/public/products").then((r) => (Array.isArray(r.data) ? r.data : r.data?.data ?? []) as WebsiteProduct[]),
  ]).then(([categories, products]) => ({ categories, products }))
    .catch(() => { websiteCache = null; return { categories: [], products: [] }; });
  return websiteCache;
}

export function useWebsiteCatalog() {
  const [data, setData] = useState<{ categories: WebsiteCategory[]; products: WebsiteProduct[] }>({ categories: [], products: [] });
  useEffect(() => {
    let alive = true;
    loadWebsiteCatalog().then((d) => alive && setData(d));
    return () => { alive = false; };
  }, []);
  return data;
}

/** Website "Sold by" → a quote unit. */
const WEB_UNITS: Record<string, string> = {
  sqft: "Sqft", sqm: "Sqm", pcs: "Nos", pc: "Nos", nos: "Nos", set: "Set", feet: "Rft", ft: "Rft", rft: "Rft",
  meter: "Mtr", metre: "Mtr", roll: "Roll", pair: "Pair", pack: "Pack", kg: "Kg",
};
export function websiteUnit(p: WebsiteProduct) {
  const v = p.specifications?.find((s) => norm(s.label) === "sold by")?.value;
  return (v && (WEB_UNITS[norm(v)] || unitDef(v)?.code)) || "Nos";
}

/** The catalogue products behind the sheet's lines — for their colour options and photos. */
export function useLineProducts(ids: number[]) {
  const [map, setMap] = useState<Record<number, Product>>({});
  const key = [...new Set(ids)].sort((a, b) => a - b).join(",");
  useEffect(() => {
    const missing = key ? key.split(",").map(Number).filter((id) => !map[id]) : [];
    if (missing.length === 0) return;
    api.get<Product[]>(`/inventory/products/lookup?ids=${missing.join(",")}`)
      .then((r) => setMap((m) => { const n = { ...m }; r.data.forEach((p) => { n[p.id] = p; }); return n; }))
      .catch(() => { /* colours just fall back to free text */ });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key]);
  const remember = (p: Product) => setMap((m) => ({ ...m, [p.id]: p }));
  return { products: map, remember };
}

/** A product's colour options; an older product with only a single colour offers that one. */
export function colorsOf(p?: Product): ProductColor[] {
  if (!p) return [];
  if (p.colors && p.colors.length) return p.colors;
  return p.color ? [{ name: p.color }] : [];
}

/** Every photo of a product: main, gallery and colour photos (deduped). */
export function photosOf(p?: Product): string[] {
  if (!p) return [];
  const all = [p.imageUrl, ...(p.imageUrls || []), ...colorsOf(p).map((c) => c.imageUrl)];
  return [...new Set(all.filter((u): u is string => !!u))];
}

/** A short spec line used as the default description of a picked product. */
export function productSummary(p: Product): string | undefined {
  if (p.description?.trim()) return p.description.trim();
  const parts = [p.brand, p.fabricComposition, p.pattern, p.fabricWidth && `${p.fabricWidth} wide`].filter(Boolean);
  return parts.length ? parts.join(" · ") : undefined;
}

export const priceOf = (p: Product) => Number(p.sellingPrice ?? p.price ?? 0);

// ---------------------------------------------------------------------------
// Add a category: a saved one, or a custom name (optionally saved to the catalogue)
// ---------------------------------------------------------------------------

const CATEGORY_LIST = "quote-category-names";

/**
 * Name a new category for the quote: pick a saved one (inventory or website), or type a new name —
 * optionally saved to the catalogue so it can be picked next time.
 */
export function NewCategoryForm({ categories, used, onAdd, onSaveCategory, onCancel, autoFocus = true }: {
  categories: InventoryCategory[];
  /** Category names already on the sheet (not offered again). */
  used: string[];
  onAdd: (name: string) => void;
  onSaveCategory: (c: InventoryCategory) => void;
  onCancel?: () => void;
  autoFocus?: boolean;
}) {
  const [name, setName] = useState("");
  const [saveToCatalog, setSaveToCatalog] = useState(true);
  const [busy, setBusy] = useState(false);
  const usedSet = new Set(used.map(norm));
  const website = useWebsiteCatalog();
  // Categories typed on earlier quotes — fetched fresh each time, so one added a minute ago shows.
  const [pastQuotes, setPastQuotes] = useState<{ name: string; quotes: number }[]>([]);
  useEffect(() => {
    let alive = true;
    inventoryApi.getCategoriesUsedOnQuotes().then((l) => alive && setPastQuotes(l || [])).catch(() => {});
    return () => { alive = false; };
  }, []);
  // Saved inventory categories, then ones used on earlier quotes (most used first), then the
  // website's — each name once, ignoring capitals.
  const all = useMemo(() => {
    const seen = new Set(categories.map((c) => norm(c.name)));
    const fromQuotes = pastQuotes.filter((c) => !seen.has(norm(c.name)) && (seen.add(norm(c.name)), true))
      .map((c, i) => ({ id: -1_000_000 - i, name: c.name } as InventoryCategory));
    const web = website.categories.filter((c) => !seen.has(norm(c.name)) && (seen.add(norm(c.name)), true))
      .map((c) => ({ id: -c.id, name: c.name } as InventoryCategory));
    return [...categories, ...fromQuotes, ...web];
  }, [categories, pastQuotes, website.categories]);
  const options = all.filter((c) => !usedSet.has(norm(c.name)));
  const t = norm(name);
  // Every saved category is offered (scrolls when long); typing narrows the list.
  const suggestions = t ? options.filter((c) => norm(c.name).includes(t)) : options;
  const saved = all.find((c) => norm(c.name) === t);
  const already = usedSet.has(t);

  const submit = async (picked?: string) => {
    const n = (picked ?? name).trim();
    if (!n) return;
    if (usedSet.has(norm(n))) { toast.error(`"${n}" is already on the quote.`); return; }
    const match = all.find((c) => norm(c.name) === norm(n));
    if (!match && saveToCatalog) {
      setBusy(true);
      try {
        onSaveCategory(await inventoryApi.createCategory({ name: n }));
      } catch {
        toast.error("Couldn't save the category to the catalogue — added to this quote only.");
      } finally {
        setBusy(false);
      }
    }
    onAdd(match?.name ?? n);
    setName("");
  };

  return (
    <div className="space-y-2.5">
      <div className="flex gap-2">
        <Input autoFocus={autoFocus} list={CATEGORY_LIST} placeholder="Category name, e.g. Curtains" className="h-10 flex-1 min-w-0"
          aria-label="New category name" maxLength={50}
          value={name} onChange={(e) => setName(e.target.value)}
          onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); submit(); } if (e.key === "Escape" && onCancel) { e.stopPropagation(); onCancel(); } }} />
        <datalist id={CATEGORY_LIST}>
          {options.map((c) => <option key={norm(c.name)} value={c.name} />)}
        </datalist>
        <Button className="h-10 bg-[#B45309] hover:bg-[#92400E] text-white" disabled={!name.trim() || already || busy} onClick={() => submit()}>
          {busy ? <Loader2 className="h-4 w-4 animate-spin" /> : <Plus className="h-4 w-4" />} Create
        </Button>
        {onCancel && <Button variant="ghost" className="h-10 px-3" onClick={onCancel}>Cancel</Button>}
      </div>
      {already && <p className="text-xs text-[#B45309]">"{name.trim()}" is already on this quote.</p>}
      {name.trim() && !saved && !already && (
        <label className="flex items-center gap-2 text-xs text-muted-foreground cursor-pointer select-none">
          <input type="checkbox" className="h-4 w-4 accent-primary" checked={saveToCatalog} onChange={(e) => setSaveToCatalog(e.target.checked)} />
          Also save it to the catalogue for future quotes
        </label>
      )}
      {suggestions.length > 0 && (
        <div>
          <p className="mb-1.5 text-[11px] font-medium uppercase tracking-wide text-muted-foreground">
            {t ? "Matching saved categories" : "Saved categories"} <span className="normal-case tracking-normal">({suggestions.length})</span>
          </p>
          <div className="flex max-h-56 flex-wrap gap-1.5 overflow-y-auto overscroll-contain pr-1">
            {suggestions.map((c) => (
              <button key={norm(c.name)} type="button" onClick={() => submit(c.name)}
                className="h-8 rounded-full border bg-background px-3 text-xs font-medium hover:border-[#D97706] hover:bg-[#FFFBEB] active:scale-[0.98]">
                {c.name}
              </button>
            ))}
          </div>
        </div>
      )}
    </div>
  );
}

// ---------------------------------------------------------------------------
// Add a product to a category: catalogue search (that category first), or a custom product
// ---------------------------------------------------------------------------

/**
 * Catalogue search for one category: inventory products (that category's when nothing is typed,
 * else anything matching) plus a few website catalogue products.
 */
export function useCatalogueSearch({ categoryId, categoryName, q, enabled, withWebsite }: {
  categoryId?: number; categoryName: string; q: string; enabled: boolean; withWebsite: boolean;
}) {
  const [results, setResults] = useState<Product[]>([]);
  const [loading, setLoading] = useState(false);
  const website = useWebsiteCatalog();
  const webResults = useMemo(() => {
    if (!withWebsite) return [];
    const cat = website.categories.find((c) => norm(c.name) === norm(categoryName)
      || norm(c.name).includes(norm(categoryName)) || norm(categoryName).includes(norm(c.name)));
    const t = norm(q);
    const inCat = (p: WebsiteProduct) => !!cat && p.categorySlug === cat.slug;
    const list = t
      ? website.products.filter((p) => norm(p.name).includes(t) || norm(p.sku).includes(t))
      : website.products.filter(inCat);
    return [...list].sort((a, b) => Number(inCat(b)) - Number(inCat(a))).slice(0, 8);
  }, [withWebsite, website, categoryName, q]);

  useEffect(() => {
    if (!enabled) return;
    const search = q.trim();
    if (!categoryId && !search) { setResults([]); return; }
    let alive = true;
    const t = setTimeout(() => {
      setLoading(true);
      const params = new URLSearchParams({ size: "20" });
      if (categoryId) params.set("categoryId", String(categoryId));
      if (search) params.set("search", search);
      api.get(`/inventory/products?${params}`)
        .then((res) => { if (alive) setResults(res.data.content || []); })
        .catch(() => { if (alive) setResults([]); })
        .finally(() => { if (alive) setLoading(false); });
    }, search ? 250 : 0);
    return () => { alive = false; clearTimeout(t); };
  }, [q, enabled, categoryId]);

  return { results, webResults, loading };
}

export const ListHeading = ({ children }: { children: React.ReactNode }) => (
  <div className="sticky top-0 z-10 border-b bg-muted/95 px-3 py-1.5 text-[10px] font-semibold uppercase tracking-wide text-muted-foreground backdrop-blur">
    {children}
  </div>
);

// ---------------------------------------------------------------------------
// Per-line cells
// ---------------------------------------------------------------------------

export function Thumb({ url, size = "h-11 w-11" }: { url?: string | null; size?: string }) {
  const [broken, setBroken] = useState(false);
  useEffect(() => setBroken(false), [url]);
  return url && !broken ? (
    <img src={resolveFileUrl(url)} alt="" onError={() => setBroken(true)}
      className={`${size} shrink-0 rounded-md border object-cover bg-muted`} />
  ) : (
    <span className={`${size} shrink-0 rounded-md border bg-muted/60 flex items-center justify-center`}>
      <ImageIcon className="h-4 w-4 text-muted-foreground/60" />
    </span>
  );
}

/**
 * The line's photo, chosen while making the quote: take one with the camera, pick one from the
 * gallery, use one of the product's own photos, or remove it. Photos are shrunk before upload.
 */
export function ImageCell({ url, options, disabled, onChange, module = "QUOTATION", size }: {
  url?: string | null;
  /** Thumbnail size classes (default 44px). */
  size?: string;
  options: string[];
  disabled: boolean;
  onChange: (url: string | null) => void;
  /** Upload folder on the server. */
  module?: string;
}) {
  const cameraRef = useRef<HTMLInputElement>(null);
  const galleryRef = useRef<HTMLInputElement>(null);
  const [busy, setBusy] = useState(false);
  const [open, setOpen] = useState(false);
  // A photo waiting in the crop/rotate editor (new pick, or the current photo being re-edited).
  const [editing, setEditing] = useState<File | null>(null);
  const upload = async (file: File) => {
    setBusy(true);
    try {
      const small = await compressImageFile(file, { maxDimension: 1200, quality: 0.8 });
      onChange((await uploadFile(small, module)).fileUrl);
    } catch {
      toast.error("Couldn't upload the photo.");
    } finally {
      setBusy(false);
    }
  };
  const onFile = (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = "";
    if (file) setEditing(file);
  };
  // Pull the current photo back from storage so it can be cropped / rotated and re-uploaded.
  const editCurrent = async () => {
    if (!url) return;
    setBusy(true);
    try {
      // Our stored photos come through the API — the storage bucket sends no CORS headers, so the
      // browser can't read them directly. Other links are tried as-is.
      const src = resolveFileUrl(url);
      let blob: Blob;
      try {
        blob = (await api.get(`/uploads/image`, { params: { url: src }, responseType: "blob" })).data;
      } catch {
        const r = await fetch(src);
        if (!r.ok) throw new Error("fetch failed");
        blob = await r.blob();
      }
      setEditing(new File([blob], "photo", { type: blob.type || "image/jpeg" }));
    } catch {
      toast.error("Couldn't open this photo for editing.");
    } finally {
      setBusy(false);
    }
  };
  if (disabled) return <Thumb url={url} size={size} />;
  return (
    <>
      {/* capture opens the rear camera straight away on phones; the other input opens the gallery */}
      <input ref={cameraRef} type="file" accept="image/*" capture="environment" className="hidden" onChange={onFile} />
      <input ref={galleryRef} type="file" accept="image/*" className="hidden" onChange={onFile} />
      <DropdownMenu open={open} onOpenChange={setOpen}>
        <DropdownMenuTrigger asChild>
          <button type="button" className="relative rounded-md focus:outline-none focus:ring-2 focus:ring-primary/30"
            title={url ? "Change photo" : "Add photo"} aria-label={url ? "Change photo" : "Add photo"}>
            <Thumb url={url} size={size} />
            {!url && !busy && (
              <span className="absolute -bottom-1 -right-1 h-4 w-4 rounded-full bg-primary text-primary-foreground flex items-center justify-center">
                <Plus className="h-3 w-3" />
              </span>
            )}
            {busy && <span className="absolute inset-0 flex items-center justify-center bg-background/70 rounded-md"><Loader2 className="h-4 w-4 animate-spin" /></span>}
          </button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="start" className="w-64 p-2 space-y-2">
          <div className="grid grid-cols-2 gap-1.5">
            <Button size="sm" variant="outline" onClick={() => { setOpen(false); cameraRef.current?.click(); }}>
              <Camera className="h-3.5 w-3.5 mr-1" /> Take photo
            </Button>
            <Button size="sm" variant="outline" onClick={() => { setOpen(false); galleryRef.current?.click(); }}>
              <ImagePlus className="h-3.5 w-3.5 mr-1" /> Gallery
            </Button>
          </div>
          {options.length > 0 && (
            <>
              <p className="px-0.5 text-[11px] text-muted-foreground">Product photos</p>
              <div className="grid grid-cols-4 gap-1.5">
                {options.map((o) => (
                  <button key={o} type="button" onClick={() => { setOpen(false); onChange(o); }}
                    className={`rounded-md ${o === url ? "ring-2 ring-primary" : ""}`}>
                    <Thumb url={o} size="h-12 w-12" />
                  </button>
                ))}
              </div>
            </>
          )}
          {url && (
            <Button size="sm" variant="outline" className="w-full" onClick={() => { setOpen(false); editCurrent(); }}>
              <Crop className="h-3.5 w-3.5 mr-1" /> Crop / edit photo
            </Button>
          )}
          {url && (
            <Button size="sm" variant="ghost" className="w-full text-destructive" onClick={() => { setOpen(false); onChange(null); }}>
              <Trash2 className="h-3.5 w-3.5 mr-1" /> Remove photo
            </Button>
          )}
        </DropdownMenuContent>
      </DropdownMenu>
      {editing && (
        <ImageEditor
          file={editing}
          fileName={editing.name}
          open
          onCancel={() => setEditing(null)}
          onSave={(f) => { setEditing(null); upload(f); }}
          defaultMaxDimension={1200}
          defaultQuality={0.8}
        />
      )}
    </>
  );
}

/** Colour as a table input box: type anything, or pick one of the product's colours. */
export function ColourBox({ value, colors, disabled, onChange, className = "", inputClassName = "" }: {
  value?: string | null;
  colors: ProductColor[];
  disabled: boolean;
  onChange: (name: string | null, color?: ProductColor) => void;
  className?: string;
  /** Extra classes for the input (e.g. a borderless table look). */
  inputClassName?: string;
}) {
  const [draft, setDraft] = useState(value ?? "");
  useEffect(() => setDraft(value ?? ""), [value]);
  const listId = useMemo(() => `colours-${Math.random().toString(36).slice(2)}`, []);
  const known = colors.find((c) => norm(c.name) === norm(draft));
  if (disabled) return <span className={`block truncate px-2 text-sm ${className}`}>{value || "—"}</span>;
  return (
    <span className={`relative block ${className}`}>
      {known?.hex && <span className="pointer-events-none absolute left-2 top-1/2 h-3 w-3 -translate-y-1/2 rounded-full border" style={{ background: known.hex }} />}
      <input value={draft} list={colors.length ? listId : undefined} placeholder="Colour" aria-label="Colour"
        className={`h-8 w-full rounded-md border border-border bg-background ${known?.hex ? "pl-6" : "pl-2"} pr-2 text-sm outline-none focus:border-ring focus:ring-2 focus:ring-ring/20 ${inputClassName}`}
        onChange={(e) => setDraft(e.target.value)}
        onBlur={() => {
          const t = draft.trim();
          if (t === (value ?? "")) return;
          onChange(t || null, colors.find((c) => norm(c.name) === norm(t)));
        }}
        onKeyDown={(e) => { if (e.key === "Enter") e.currentTarget.blur(); if (e.key === "Escape") { setDraft(value ?? ""); e.currentTarget.blur(); } }} />
      {colors.length > 0 && (
        <datalist id={listId}>{colors.map((c) => <option key={c.name} value={c.name} />)}</datalist>
      )}
    </span>
  );
}

/** Colour: one of the product's colours (with swatch), or any custom text. */
export function ColorCell({ value, colors, disabled, onChange }: {
  value?: string | null;
  colors: ProductColor[];
  disabled: boolean;
  onChange: (name: string | null, color?: ProductColor) => void;
}) {
  const known = colors.find((c) => norm(c.name) === norm(value));
  const [custom, setCustom] = useState(false);
  const [draft, setDraft] = useState(value ?? "");
  useEffect(() => setDraft(value ?? ""), [value]);
  const swatch = known?.hex;

  if (disabled) {
    return value ? (
      <span className="inline-flex items-center gap-1 text-xs text-muted-foreground">
        {swatch && <Swatch hex={swatch} />}{value}
      </span>
    ) : null;
  }

  if (colors.length > 0 && !custom && (!value || known)) {
    return (
      <span className="inline-flex items-center gap-1">
        {swatch && <Swatch hex={swatch} />}
        <select value={known?.name ?? ""} aria-label="Colour"
          className="h-6 max-w-[6.5rem] rounded-md border border-transparent bg-transparent px-1 text-xs text-muted-foreground outline-none cursor-pointer hover:border-border hover:text-foreground focus:border-primary"
          onChange={(e) => {
            if (e.target.value === "__custom") { setCustom(true); return; }
            const c = colors.find((x) => x.name === e.target.value);
            onChange(c?.name ?? null, c);
          }}>
          <option value="">+ Colour</option>
          {colors.map((c) => <option key={c.name} value={c.name}>{c.name}</option>)}
          <option value="__custom">Other colour…</option>
        </select>
      </span>
    );
  }

  return (
    <span className="inline-flex items-center gap-1">
      <input value={draft} placeholder="+ Colour" aria-label="Colour"
        className="h-6 w-[4.5rem] focus:w-32 transition-[width] rounded-md border border-transparent bg-transparent px-1 text-xs outline-none placeholder:text-muted-foreground hover:border-border focus:border-primary focus:bg-background"
        autoFocus={custom}
        onChange={(e) => setDraft(e.target.value)}
        onBlur={() => { setCustom(false); if (draft.trim() !== (value ?? "")) onChange(draft.trim() || null); }}
        onKeyDown={(e) => { if (e.key === "Enter") e.currentTarget.blur(); if (e.key === "Escape") { setDraft(value ?? ""); setCustom(false); } }} />
      {colors.length > 0 && value && !known && (
        <button type="button" className="text-muted-foreground hover:text-foreground" aria-label="Pick from colours"
          onClick={() => onChange(null)}><X className="h-3.5 w-3.5" /></button>
      )}
    </span>
  );
}

const Swatch = ({ hex }: { hex: string }) => (
  <span className="h-3.5 w-3.5 shrink-0 rounded-full border" style={{ background: hex }} />
);

/** Optional line discount: hidden behind "+ Discount" until used; % or ₹. */
export function DiscountCell({ type, value, amount, disabled, onChange, selectClassName = "" }: {
  /** Extra classes for the dropdown (e.g. a borderless table look). */
  selectClassName?: string;
  type?: "PERCENT" | "FLAT" | null;
  value?: number | null;
  amount?: number | null;
  disabled: boolean;
  onChange: (type: "PERCENT" | "FLAT" | null, value: number | null) => void;
}) {
  const v = Number(value ?? 0);
  const has = v > 0;
  const flat = type === "FLAT";
  const [custom, setCustom] = useState(false);
  if (disabled) {
    return <span className="block px-2 text-sm tabular-nums text-muted-foreground">{has ? (flat ? inr(v) : `${v}%`) : "0%"}</span>;
  }
  if (custom) {
    // Any other % or a flat ₹ amount.
    return (
      <div className="flex items-center gap-1">
        <button type="button" title="Switch % / ₹"
          onClick={() => onChange(flat ? "PERCENT" : "FLAT", has ? v : null)}
          className="h-8 w-7 shrink-0 rounded-md border border-border bg-background text-xs font-semibold">
          {flat ? "₹" : "%"}
        </button>
        <NumCell value={has ? v : null} placeholder="0" className="!border-border !bg-background"
          onCommit={(n) => { setCustom(false); onChange(n && n > 0 ? (type ?? "PERCENT") : null, n && n > 0 ? n : null); }} />
      </div>
    );
  }
  // A plain dropdown like the mockup: common % values, the current one, and "Other…".
  const presets = [0, 5, 10, 15, 20];
  const current = !has ? "P0" : flat ? `F${v}` : `P${v}`;
  const options = presets.map((p) => `P${p}`);
  if (!options.includes(current)) options.splice(1, 0, current);
  const label = (o: string) => (o.startsWith("F") ? inr(Number(o.slice(1))) : `${o.slice(1)}%`);
  return (
    <select value={current} aria-label="Discount" title={has ? `− ${inr(amount)}` : "No discount"}
      className={`h-8 w-full rounded-md border border-border bg-background px-2 text-sm tabular-nums outline-none focus:border-ring focus:ring-2 focus:ring-ring/20 ${selectClassName}`}
      onChange={(e) => {
        const o = e.target.value;
        if (o === "other") { setCustom(true); return; }
        const n = Number(o.slice(1));
        if (o.startsWith("F")) return;
        onChange(n > 0 ? "PERCENT" : null, n > 0 ? n : null);
      }}>
      {options.map((o) => <option key={o} value={o}>{label(o)}</option>)}
      <option value="other">Other…</option>
    </select>
  );
}

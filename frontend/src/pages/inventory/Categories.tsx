import { useCallback, useEffect, useMemo, useState } from "react";
import { Link } from "react-router-dom";
import { FolderPlus, FolderTree, Loader2, Pencil, Plus, Search, Tags, Trash2 } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import {
  Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle,
} from "@/components/ui/dialog";
import ResponsiveList, { type Column } from "@/components/ui/responsive-list";
import { toast } from "@/components/ui/toast";
import { inventoryApi, type CategorySummary } from "@/api/inventoryApi";

type Draft = { id?: number; name: string; code: string; description: string; parentId: string };
const EMPTY: Draft = { name: "", code: "", description: "", parentId: "" };

const errMsg = (e: unknown, fallback: string) =>
  (e as { response?: { data?: { message?: string } } })?.response?.data?.message || fallback;

/**
 * Inventory → Categories: the product categories used across Material Master and the quote's
 * "New category" picker. Add, rename, re-parent or delete them; names typed on earlier quotes but
 * never saved are listed below so they can be added in one tap.
 */
export default function Categories() {
  const [rows, setRows] = useState<CategorySummary[]>([]);
  const [fromQuotes, setFromQuotes] = useState<{ name: string; quotes: number }[]>([]);
  const [loading, setLoading] = useState(true);
  const [q, setQ] = useState("");
  const [draft, setDraft] = useState<Draft | null>(null);
  const [saving, setSaving] = useState(false);
  const [deleting, setDeleting] = useState<CategorySummary | null>(null);
  const [busyName, setBusyName] = useState<string | null>(null);

  const load = useCallback(() => {
    setLoading(true);
    Promise.all([
      inventoryApi.getCategorySummary(),
      inventoryApi.getCategoriesUsedOnQuotes().catch(() => []),
    ])
      .then(([cats, used]) => { setRows(cats); setFromQuotes(used); })
      .catch((e) => toast.error(errMsg(e, "Couldn't load categories.")))
      .finally(() => setLoading(false));
  }, []);
  useEffect(load, [load]);

  const shown = useMemo(() => {
    const t = q.trim().toLowerCase();
    return t ? rows.filter((r) => [r.name, r.code, r.parentName, r.description].some((v) => v?.toLowerCase().includes(t))) : rows;
  }, [rows, q]);

  // Names used on quotes that aren't catalogue categories yet.
  const unsaved = useMemo(() => {
    const have = new Set(rows.map((r) => r.name.trim().toLowerCase()));
    const t = q.trim().toLowerCase();
    return fromQuotes.filter((c) => !have.has(c.name.trim().toLowerCase()) && (!t || c.name.toLowerCase().includes(t)));
  }, [rows, fromQuotes, q]);

  const save = async () => {
    if (!draft) return;
    const name = draft.name.trim();
    if (!name) { toast.error("Enter a category name."); return; }
    setSaving(true);
    const body = {
      name,
      code: draft.code.trim() || undefined,
      description: draft.description.trim() || undefined,
      parent: draft.parentId ? { id: Number(draft.parentId) } : null,
    };
    try {
      if (draft.id) await inventoryApi.updateCategory(draft.id, body);
      else await inventoryApi.createCategory(body);
      toast.success(draft.id ? `Saved "${name}".` : `Added "${name}".`);
      setDraft(null);
      load();
    } catch (e) {
      toast.error(errMsg(e, "Couldn't save the category."));
    } finally {
      setSaving(false);
    }
  };

  const remove = async () => {
    if (!deleting) return;
    setSaving(true);
    try {
      await inventoryApi.deleteCategory(deleting.id);
      toast.success(`Deleted "${deleting.name}".`);
      setDeleting(null);
      load();
    } catch (e) {
      toast.error(errMsg(e, "Couldn't delete the category."));
    } finally {
      setSaving(false);
    }
  };

  const addFromQuote = async (name: string) => {
    setBusyName(name);
    try {
      await inventoryApi.createCategory({ name });
      toast.success(`Added "${name}" to the catalogue.`);
      load();
    } catch (e) {
      toast.error(errMsg(e, "Couldn't add the category."));
    } finally {
      setBusyName(null);
    }
  };

  const edit = (r: CategorySummary) => setDraft({
    id: r.id, name: r.name, code: r.code ?? "", description: r.description ?? "", parentId: r.parentId ? String(r.parentId) : "",
  });

  const blockReason = (r: CategorySummary) =>
    r.hasChildren ? "Has sub-categories — move or delete them first"
      : r.products > 0 ? `${r.products} product${r.products === 1 ? "" : "s"} use it — move them first` : null;

  const actions = (r: CategorySummary) => {
    const blocked = blockReason(r);
    return (
      <div className="flex items-center justify-end gap-0.5" onClick={(e) => e.stopPropagation()}>
        <Button variant="ghost" size="icon" className="h-8 w-8" title="Edit" aria-label={`Edit ${r.name}`} onClick={() => edit(r)}>
          <Pencil className="h-4 w-4" />
        </Button>
        <Button variant="ghost" size="icon" className="h-8 w-8 text-rose-600 hover:bg-rose-50 hover:text-rose-700 disabled:text-slate-300"
          title={blocked ?? "Delete"} aria-label={`Delete ${r.name}`} disabled={!!blocked} onClick={() => setDeleting(r)}>
          <Trash2 className="h-4 w-4" />
        </Button>
      </div>
    );
  };

  const count = (n: number, one: string, many: string) =>
    <span className={n ? "text-slate-700" : "text-slate-400"}>{n} {n === 1 ? one : many}</span>;

  const columns: Column<CategorySummary>[] = [
    {
      key: "name", header: "Category", cell: (r) => (
        <div className="min-w-[10rem]">
          <div className="font-semibold text-slate-900">{r.name}</div>
          {r.description && <div className="text-xs text-muted-foreground line-clamp-1">{r.description}</div>}
        </div>
      ),
    },
    { key: "code", header: "Code", cellClassName: "whitespace-nowrap text-sm text-slate-600", cell: (r) => r.code || "—" },
    { key: "parent", header: "Parent", cellClassName: "whitespace-nowrap text-sm text-slate-600", cell: (r) => r.parentName || "—" },
    { key: "products", header: "Products", cellClassName: "whitespace-nowrap text-sm tabular-nums", cell: (r) => count(r.products, "product", "products") },
    { key: "quotes", header: "Used on quotes", cellClassName: "whitespace-nowrap text-sm tabular-nums", cell: (r) => count(r.quotes, "quote", "quotes") },
    { key: "actions", header: "", headClassName: "text-right", cellClassName: "text-right", cell: actions },
  ];

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center gap-2">
        <div>
          <h2 className="text-lg font-semibold text-slate-900">Categories</h2>
          <p className="text-sm text-muted-foreground">{rows.length} saved · used in Material Master and when building quotes.</p>
        </div>
        <div className="ml-auto flex w-full gap-2 sm:w-auto">
          <div className="relative flex-1 sm:w-64">
            <Search className="pointer-events-none absolute left-2.5 top-1/2 h-4 w-4 -translate-y-1/2 text-slate-400" />
            <Input value={q} onChange={(e) => setQ(e.target.value)} placeholder="Search categories…" className="h-9 pl-8" aria-label="Search categories" />
          </div>
          <Button size="sm" className="h-9" onClick={() => setDraft({ ...EMPTY })}><Plus className="h-4 w-4" /> Add category</Button>
        </div>
      </div>

      <div className="rounded-2xl border border-slate-100 bg-white">
        <ResponsiveList
          items={shown}
          columns={columns}
          getRowKey={(r) => r.id}
          onRowClick={edit}
          loading={loading}
          emptyIcon={Tags}
          emptyTitle={q ? "No matching categories" : "No categories yet"}
          emptyDescription={q ? "Try another name." : "Add one here, or save one from the quote list below."}
          renderCard={(r) => (
            <div className="flex items-start gap-3">
              <div className="min-w-0 flex-1">
                <div className="font-semibold text-slate-900">{r.name}{r.code && <span className="ml-1.5 text-xs font-normal text-slate-400">{r.code}</span>}</div>
                {r.parentName && <div className="text-xs text-slate-500">in {r.parentName}</div>}
                <div className="mt-1 flex flex-wrap gap-x-3 text-xs">
                  {count(r.products, "product", "products")}
                  {count(r.quotes, "quote", "quotes")}
                </div>
              </div>
              {actions(r)}
            </div>
          )}
        />
      </div>

      {!loading && unsaved.length > 0 && (
        <section className="rounded-2xl border border-amber-200 bg-amber-50/50 p-4">
          <div className="flex items-start gap-2">
            <FolderTree className="mt-0.5 h-5 w-5 text-amber-700" />
            <div>
              <h3 className="text-sm font-semibold text-amber-900">Used on quotes, not saved yet ({unsaved.length})</h3>
              <p className="text-xs text-amber-800/80">These names were typed on earlier quotes. They already show in the quote's category list — add one here to manage it with the rest.</p>
            </div>
          </div>
          <div className="mt-3 flex flex-wrap gap-2">
            {unsaved.map((c) => (
              <button key={c.name} type="button" disabled={busyName === c.name} onClick={() => addFromQuote(c.name)}
                className="inline-flex h-8 items-center gap-1.5 rounded-full border border-amber-300 bg-white px-3 text-xs font-medium text-amber-900 hover:bg-amber-100 disabled:opacity-60">
                {busyName === c.name ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <FolderPlus className="h-3.5 w-3.5" />}
                {c.name} <span className="text-amber-700/70">· {c.quotes} quote{c.quotes === 1 ? "" : "s"}</span>
              </button>
            ))}
          </div>
        </section>
      )}

      <p className="text-xs text-muted-foreground">
        Website categories are managed under <Link to="/website" className="font-medium text-emerald-700 hover:underline">Website</Link>.
        Renaming a category here doesn't change quotes already made with the old name.
      </p>

      {/* Add / edit */}
      <Dialog open={!!draft} onOpenChange={(o) => { if (!o && !saving) setDraft(null); }}>
        <DialogContent className="max-w-md">
          <DialogHeader>
            <DialogTitle>{draft?.id ? "Edit category" : "Add category"}</DialogTitle>
            <DialogDescription>Products and quote lines are grouped by category.</DialogDescription>
          </DialogHeader>
          {draft && (
            <form className="space-y-3" onSubmit={(e) => { e.preventDefault(); save(); }}>
              <div className="space-y-1.5">
                <Label htmlFor="cat-name">Name</Label>
                <Input id="cat-name" autoFocus maxLength={100} value={draft.name} placeholder="e.g. Curtains"
                  onChange={(e) => setDraft({ ...draft, name: e.target.value })} />
              </div>
              <div className="grid grid-cols-2 gap-3">
                <div className="space-y-1.5">
                  <Label htmlFor="cat-code">Code <span className="font-normal text-muted-foreground">(optional)</span></Label>
                  <Input id="cat-code" maxLength={30} value={draft.code} placeholder="e.g. CUR"
                    onChange={(e) => setDraft({ ...draft, code: e.target.value })} />
                </div>
                <div className="space-y-1.5">
                  <Label htmlFor="cat-parent">Parent <span className="font-normal text-muted-foreground">(optional)</span></Label>
                  <select id="cat-parent" value={draft.parentId} onChange={(e) => setDraft({ ...draft, parentId: e.target.value })}
                    className="h-9 w-full rounded-md border border-input bg-background px-2 text-sm">
                    <option value="">None (top level)</option>
                    {rows.filter((r) => r.id !== draft.id).map((r) => <option key={r.id} value={r.id}>{r.name}</option>)}
                  </select>
                </div>
              </div>
              <div className="space-y-1.5">
                <Label htmlFor="cat-desc">Description <span className="font-normal text-muted-foreground">(optional)</span></Label>
                <textarea id="cat-desc" rows={2} maxLength={500} value={draft.description}
                  onChange={(e) => setDraft({ ...draft, description: e.target.value })}
                  className="w-full rounded-md border border-input bg-background px-3 py-2 text-sm" />
              </div>
              <DialogFooter>
                <Button type="button" variant="ghost" disabled={saving} onClick={() => setDraft(null)}>Cancel</Button>
                <Button type="submit" disabled={saving || !draft.name.trim()}>
                  {saving && <Loader2 className="h-4 w-4 animate-spin" />} {draft.id ? "Save" : "Add category"}
                </Button>
              </DialogFooter>
            </form>
          )}
        </DialogContent>
      </Dialog>

      {/* Delete */}
      <Dialog open={!!deleting} onOpenChange={(o) => { if (!o && !saving) setDeleting(null); }}>
        <DialogContent className="max-w-sm">
          <DialogHeader>
            <DialogTitle>Delete "{deleting?.name}"?</DialogTitle>
            <DialogDescription>
              It's removed from the catalogue.
              {deleting && deleting.quotes > 0 && <> The {deleting.quotes} quote{deleting.quotes === 1 ? "" : "s"} already using the name keep their lines, so it still shows in the quote category list.</>}
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="ghost" disabled={saving} onClick={() => setDeleting(null)}>Cancel</Button>
            <Button className="bg-rose-600 text-white hover:bg-rose-700" disabled={saving} onClick={remove}>
              {saving && <Loader2 className="h-4 w-4 animate-spin" />} Delete
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  );
}

import { BaseInput } from '@/components/ui/input';
import { useCallback, useEffect, useState } from "react";
import { useParams, Link, useSearchParams, useNavigate } from "react-router-dom";
import {
  ArrowLeft, CheckCircle2, MoreVertical, XCircle, Check, CalendarClock, CalendarPlus,
  LayoutGrid, ListChecks, Activity as ActivityIcon, FileText, Route, Clock, RotateCcw, Star,
  ChevronDown, ChevronRight, ChevronUp, Undo2, FolderKanban, UserPlus, Phone, MessageCircle, Mail, MapPin, Navigation,
  NotebookPen, Trash2, Pencil, Crown, Tag, PhoneCall, XOctagon, UserCheck, Users, Package, ClipboardList, ClipboardCheck, Calculator, Rocket, LocateFixed } from "lucide-react";
import { Button } from "@/components/ui/button";
import DeleteWithRemarkDialog from "@/components/DeleteWithRemarkDialog";
import { Skeleton } from "@/components/ui/skeleton";
import { Tabs, TabsContent } from "@/components/ui/tabs";
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import {
  DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuSeparator, DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { leadApi } from "./leads/leadApi";
import { toast } from "@/components/ui/toast";
import api from "@/lib/api";
import {
  LEAD_STATUSES,
  formatDate, statusStyle, JOURNEY_STAGE_META,
  type JourneyStage, type Lead, type UserSummary,
} from "./leads/constants";
import { SelectField, TextAreaField, selectClass } from "./leads/fields";
import { useGoBack } from "@/hooks/useGoBack";
import { useAuth } from "@/hooks/useAuth";
import { useLeadAccess } from "./leads/useLeadAccess";
import LeadFormDialog from "./leads/LeadFormDialog";
import LaterFollowUpDialog from "./leads/LaterFollowUpDialog";
import { apiError } from "@/lib/apiError";
import ShareCatalogueDialog from "@/components/leads/ShareCatalogueDialog";
import type { LeadManager } from "./leads/leadApi";
import ConvertLeadDialog from "./leads/ConvertLeadDialog";
import { useLeadJourney, type JourneyStepId } from "./leads/journey";
import { LeadJourneyBar } from "./leads/LeadHeader";
import { waLink } from "./projectCommandCenter/ProjectJourneyHeader";
import { enquiryDetails, enquiryLabel, enquiryTypeOf, splitList } from "./leads/enquiry";
import OverviewTab from "./leads/tabs/OverviewTab";
import EntityDailyReports from "@/components/hr/EntityDailyReports";
import SalesJourneyTab from "./leads/tabs/SalesJourneyTab";
import LeadTasksHub from "./leads/tabs/LeadTasksHub";
import ActivityTab from "./leads/tabs/ActivityTab";
import DocumentsTab from "./leads/tabs/DocumentsTab";
import TimelineTab from "./leads/tabs/TimelineTab";
import { getBestPosition, locationErrorMessage } from "@/lib/geo";
import { leadLocation } from "@/lib/leadLocation";
import { LocationMark } from "@/components/LocationMark";

// The consolidated tab set, in working order: read the lead → do the sales work → everything else.
// Old deep-links (?tab=measurements, ?tab=followups, …) still resolve to their new home.
const TABS = ["overview", "journey", "tasks", "activity", "documents", "timeline"] as const;
const TAB_ITEMS: [string, string, React.ComponentType<{ className?: string }>][] = [
  ["overview", "Overview", LayoutGrid], ["journey", "Sales Journey", Route], ["tasks", "Tasks", ListChecks],
  ["activity", "Activity", ActivityIcon], ["documents", "Documents", FileText], ["timeline", "Timeline", Clock],
];
const LEGACY_TAB_MAP: Record<string, string> = {
  customer: "overview", requirements: "overview",
  sitevisits: "journey", measurements: "journey", boqs: "journey", quotations: "journey",
  projects: "journey", taskdata: "tasks",
  followups: "activity", communication: "activity", notes: "activity",
};
function normalizeTab(t: string) {
  return (TABS as readonly string[]).includes(t) ? t : LEGACY_TAB_MAP[t] || "overview";
}

/** Icon per lead stage — colours/labels come from JOURNEY_STAGE_META (shared with the Leads list). */
const STAGE_ICONS: Record<JourneyStage, React.ElementType> = {
  REQUIREMENT: PhoneCall, COLLECTED: ClipboardCheck, QUOTE: FileText, LATER: CalendarClock, PROJECT: FolderKanban, COMPLETED: CheckCircle2, LOST: XOctagon,
};

const PILL = "inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-[11px] font-bold uppercase tracking-wide";

type PrimaryAction =
  | { kind: "button"; label: string; icon: React.ComponentType<{ className?: string }>; onClick: () => void }
  | { kind: "link"; label: string; icon: React.ComponentType<{ className?: string }>; to: string };

export default function LeadProfile() {
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();
  const goBack = useGoBack("/leads");
  const [lead, setLead] = useState<Lead | null>(null);
  const [users, setUsers] = useState<UserSummary[]>([]);
  const [loading, setLoading] = useState(true);
  const [activeTab, setActiveTabState] = useState(normalizeTab(searchParams.get("tab") || "overview"));
  // The open tab lives in ?tab= too, so in-page links (e.g. the Quote's "Drawings & photos") can switch it.
  const tabParam = searchParams.get("tab");
  useEffect(() => { if (tabParam) setActiveTabState(normalizeTab(tabParam)); }, [tabParam]);
  const setActiveTab = (tab: string) => {
    setActiveTabState(tab);
    setSearchParams((p) => { p.set("tab", tab); return p; }, { replace: true });
  };
  // Set by the header (journey bar / primary action) to jump into the Journey tab at the right stage.
  const [focusStep, setFocusStep] = useState<{ id: JourneyStepId; nonce: number } | null>(null);
  const [editOpen, setEditOpen] = useState(false);
  const [convertOpen, setConvertOpen] = useState(false);
  const [assignOpen, setAssignOpen] = useState(false);
  const [lostOpen, setLostOpen] = useState(false);
  const [catalogueOpen, setCatalogueOpen] = useState(false);
  const [deleteOpen, setDeleteOpen] = useState(false);
  const [undoOpen, setUndoOpen] = useState(false);
  const [reopenOpen, setReopenOpen] = useState(false);
  const [winBackOpen, setWinBackOpen] = useState(false);
  const [laterOpen, setLaterOpen] = useState(false);
  const [manager, setManager] = useState<LeadManager | null>(null);
  // Employees assigned to this lead's workflow tasks (Requirement → Site Visit → Quote …), de-duplicated.
  const [team, setTeam] = useState<{ id: string; name: string; role: string }[]>([]);
  const { isAdmin } = useAuth();
  const [stamp, setStamp] = useState<{ setBy?: string; setAt?: string } | null>(null);
  const [pinning, setPinning] = useState(false);
  const access = useLeadAccess(id);
  // Phones: once the content is scrolled, the pinned header folds to name + tabs so the page itself has
  // room (the full header is ~40% of a phone screen). Tablet / desktop keep the full header — the
  // fold only ever applies through max-sm: classes. The chevron opens it again by hand.
  const [scrolled, setScrolled] = useState(false);
  const [manualOpen, setManualOpen] = useState(false);
  const fold = scrolled && !manualOpen;
  const onContentScroll = (e: React.UIEvent<HTMLDivElement>) => {
    const el = e.currentTarget;
    // Fold past 72px, unfold only near the top (hysteresis), and only when there's real scrolling to do —
    // folding gives the content more room, which must not flip it straight back.
    if (!scrolled && el.scrollTop > 72 && el.scrollHeight - el.clientHeight > 240) setScrolled(true);
    else if (scrolled && el.scrollTop < 8) { setScrolled(false); setManualOpen(false); }
  };

  const fetchLead = useCallback(() => {
    if (!id) return;
    leadApi.getWorkflowTasks(id)
      .then((res) => {
        const seen = new Map<string, { id: string; name: string; role: string }>();
        (res.data || []).forEach((t: any) => (t.assignees || []).forEach((a: any) => {
          if (a?.name) seen.set(`${a.resourceType}:${a.resourceId}`, { id: `${a.resourceType}:${a.resourceId}`, name: a.name, role: "" });
        }));
        setTeam([...seen.values()]);
      })
      .catch(() => setTeam([]));
    leadApi.get(id)
      .then((res) => setLead(res.data))
      .catch((err) => console.error("Failed to fetch lead", err))
      .finally(() => setLoading(false));
  }, [id]);

  useEffect(() => {
    if (id && lead?.locationSetAt) leadApi.location(id).then((r) => setStamp(r.data)).catch(() => setStamp(null));
    else setStamp(null);
  }, [id, lead?.locationSetAt]);

  const journey = useLeadJourney(id || "", lead);

  const goToStep = (stepId: JourneyStepId) => {
    setFocusStep({ id: stepId, nonce: Date.now() });
    setActiveTab("journey");
  };

  useEffect(() => {
    fetchLead();
    leadApi.assignableUsers().then((res) => setUsers(res.data)).catch(console.error);
    if (id) leadApi.leadManager(id).then((res) => setManager(res.data)).catch(() => setManager(null));
  }, [fetchLead, id]);

  if (loading) {
    return (
      <div className="p-4 sm:p-6 lg:p-8 space-y-4">
        <Skeleton className="h-36 w-full rounded-2xl" />
        <div className="grid grid-cols-3 gap-2.5">
          <Skeleton className="h-16 rounded-2xl" /><Skeleton className="h-16 rounded-2xl" /><Skeleton className="h-16 rounded-2xl" />
        </div>
        <Skeleton className="h-12 w-full rounded-2xl" />
        <Skeleton className="h-64 w-full rounded-2xl" />
      </div>
    );
  }
  if (!lead || !id) {
    return (
      <div className="p-8 space-y-3">
        <p className="text-destructive font-medium">Couldn't load this lead.</p>
        <Button variant="outline" onClick={goBack}><ArrowLeft className="h-4 w-4 mr-2" /> Back to leads</Button>
      </div>
    );
  }

  const isOpen = !lead.isConverted && !["Lost", "Cancelled"].includes(lead.status);
  const isLost = lead.status === "Lost";
  const stageMeta = lead.journeyStage ? JOURNEY_STAGE_META[lead.journeyStage] : undefined;
  const StageIcon = lead.journeyStage ? STAGE_ICONS[lead.journeyStage] : Crown;
  const canReopen = isLost && lead.canReopen !== false;
  const isParked = isOpen && !!lead.laterSince;
  const backFromLater = () =>
    leadApi.backFromLater(lead.id)
      .then(() => { toast.success("Lead moved back"); fetchLead(); })
      .catch((e) => toast.error(apiError(e, "Couldn't move the lead back.")));
  const project = lead.convertedToProject || journey.records.projects[0];

  const phone = lead.mobileNumber;
  const whatsapp = lead.whatsappNumber || lead.mobileNumber;
  const place = lead.city || lead.district || lead.state;
  const mapQuery = [lead.siteAddress || lead.address, lead.city, lead.district, lead.state, lead.pincode]
    .map((p) => (p || "").trim()).filter(Boolean).join(", ");
  const location = leadLocation(lead);
  const setPin = async () => {
    if (location.kind === "pin" && !window.confirm("Replace the saved GPS pin with where you are now?")) return;
    setPinning(true);
    try {
      const fix = await getBestPosition();
      if (!fix) { toast.error(await locationErrorMessage()); return; }
      const res = await leadApi.setLocation(lead.id, { latitude: fix.lat, longitude: fix.lng });
      setStamp(res.data);
      toast.success(`Location saved (within ${Math.round(fix.accuracy)} m)`);
      fetchLead();
    } catch (e) {
      toast.error(apiError(e, "Couldn't save the location."));
    } finally {
      setPinning(false);
    }
  };
  const enquiry = enquiryTypeOf(lead);
  const products = (lead.requirementProduct || "").split(",").map((s) => s.trim()).filter(Boolean);
  const shownProducts = products.slice(0, 4);
  const dot = isOpen ? "bg-emerald-500" : isLost ? "bg-rose-500" : "bg-slate-400";

  // One primary action, chosen by where the deal really is (from records, not the status dropdown).
  const primary: PrimaryAction | null = (() => {
    if (isOpen && journey.currentStep) {
      switch (journey.currentStep.id) {
        case "requirement": return !access.edit ? null : { kind: "button", label: "Add requirement", icon: ClipboardList, onClick: () => setEditOpen(true) };
        case "quote": return { kind: "button", label: journey.currentStep.actionLabel, icon: Calculator, onClick: () => goToStep("quote") };
        case "convert": return { kind: "button", label: "Create Project", icon: Rocket, onClick: () => goToStep("quote") };
      }
    }
    if (project?.id) return { kind: "link", label: "View Project", icon: FolderKanban, to: `/projects/${project.id}` };
    if (canReopen && access.close) return { kind: "button", label: "Reopen Lead", icon: RotateCcw, onClick: () => setReopenOpen(true) };
    return null;
  })();

  const renderPrimary = () => {
    if (!primary) return null;
    const Icon = primary.icon;
    const cls = "h-9 min-w-0 flex-1 @3xl:flex-none whitespace-nowrap rounded-lg bg-emerald-800 hover:bg-emerald-900 px-4 font-semibold text-white shadow-[0_4px_14px_-4px_rgba(0,53,34,0.45)] transition hover:-translate-y-px";
    const inner = <><Icon className="w-4 h-4 mr-2" /> {primary.label} <ChevronRight className="w-4 h-4 ml-1.5" /></>;
    return primary.kind === "link"
      ? <Button asChild className={cls}><Link to={primary.to}>{inner}</Link></Button>
      : <Button className={cls} disabled={journey.loading && isOpen} onClick={primary.onClick}>{inner}</Button>;
  };

  // Click a star to set the rating (or the current top star again to clear). Sends the full lead with
  // the new rating — updateLead is a full replace — mirroring the Overview save cleanup.
  const setRating = (star: number) => {
    if (!isOpen) return;
    const payload: any = { ...lead, rating: lead.rating === star ? null : star };
    ["estimatedBudget", "minimumBudget", "maximumBudget", "expectedProjectValue",
      "areaSqft", "expectedWorkArea", "floorCount"].forEach((k) => {
      if (payload[k] === "" || payload[k] == null) delete payload[k];
    });
    ["expectedStartDate", "expectedEndDate", "preferredCompletionDate", "nextFollowUpDate"].forEach((k) => {
      if (!payload[k]) delete payload[k];
    });
    if (payload.assignedSalesExecutive?.id) payload.assignedSalesExecutive = { id: payload.assignedSalesExecutive.id };
    else delete payload.assignedSalesExecutive;
    if (payload.assignedDesigner?.id) payload.assignedDesigner = { id: payload.assignedDesigner.id };
    else delete payload.assignedDesigner;
    if (payload.assignedEngineer?.id) payload.assignedEngineer = { id: payload.assignedEngineer.id };
    else delete payload.assignedEngineer;
    payload.rating = lead.rating === star ? null : star; // re-apply after cleanup (null passes through)
    delete payload.projectManager;
    delete payload.convertedToCustomer;
    delete payload.convertedToProject;
    delete payload.referredByCustomer;
    delete payload.referredByEmployee;
    leadApi.update(lead.id, payload)
      .then(() => { toast.success("Rating updated"); fetchLead(); })
      .catch((err) => {
        console.error("Failed to update rating", err);
        toast.error(err?.response?.data?.message || "Couldn't save the rating.");
      });
  };

  const CHIP_SM = "inline-flex shrink-0 items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-2.5 py-1 text-[13px] shadow-sm whitespace-nowrap [&>svg]:shrink-0";

  return (
    <Tabs value={activeTab} onValueChange={setActiveTab}
      className="@container flex flex-col h-full bg-slate-50/50 overflow-hidden animate-in fade-in">
      {/* Pinned: compact header card, stage bar and tabs stay put; only the tab content scrolls. */}
      <div className={`shrink-0 z-20 px-4 sm:px-6 lg:px-8 pt-3 pb-2 space-y-2 border-b border-slate-200/70 bg-slate-50/95 backdrop-blur-sm ${fold ? "max-sm:pt-2 max-sm:pb-1.5 max-sm:space-y-1.5 max-sm:shadow-sm" : ""}`}>
        <div className={`rounded-2xl border border-slate-100 bg-gradient-to-br from-white via-white to-emerald-50/50 px-3 sm:px-4 py-2.5 shadow-[0_4px_20px_-12px_rgba(15,23,42,0.15)] ${fold ? "max-sm:py-1.5" : ""}`}>
          <div className="flex flex-wrap @3xl:flex-nowrap items-center gap-x-3 gap-y-2">
            {/* Identity */}
            <div className="flex min-w-0 flex-1 items-center gap-2.5">
              <button type="button" onClick={goBack} title="Back" aria-label="Back"
                className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-slate-200 bg-white text-slate-500 hover:text-slate-900">
                <ArrowLeft className="h-4 w-4" />
              </button>
              <div className="relative shrink-0">
                <div className={`flex h-10 w-10 items-center justify-center rounded-full bg-emerald-50 text-lg font-bold ${fold ? "max-sm:h-8 max-sm:w-8 max-sm:text-base" : ""} text-emerald-800 ring-1 ring-emerald-100`}>
                  {(lead.name || "?").trim().charAt(0).toUpperCase()}
                </div>
                <span className={`absolute -bottom-0.5 -right-0.5 h-3 w-3 rounded-full ring-2 ring-white ${dot}`}
                  title={isOpen ? "Open lead" : isLost ? "Lost" : "Closed"} aria-hidden />
              </div>
              <div className="min-w-0">
                <div className="flex min-w-0 flex-wrap @xl:flex-nowrap items-center gap-x-2 gap-y-0.5">
                  <h1 className="min-w-0 max-w-full truncate text-lg @lg:text-xl font-bold tracking-tight text-slate-900">{lead.name}</h1>
                  {stageMeta ? (
                    // Lead stage — worked out automatically from documents / quote / project; never set by hand.
                    <span title={`Stage: ${stageMeta.label}`}
                      className={`inline-flex shrink-0 items-center gap-1 rounded-full px-2 py-0.5 text-xs font-semibold ${stageMeta.className}`}>
                      <StageIcon className="h-3 w-3" />
                      {stageMeta.label}
                    </span>
                  ) : (
                    <span className={`inline-flex shrink-0 items-center gap-1 rounded-full px-2 py-0.5 text-xs font-semibold ${statusStyle(lead.status)}`}>
                      {lead.status === "New" ? <Crown className="h-3 w-3" /> : <span className="h-1.5 w-1.5 rounded-full bg-current" />}
                      {lead.status}
                    </span>
                  )}
                  {lead.quoteApproved && (
                    <span className={`${PILL} shrink-0 bg-emerald-100 text-emerald-800 normal-case tracking-normal`}>
                      <CheckCircle2 className="h-3 w-3" /> Approved – convert to project
                    </span>
                  )}
                  {!stageMeta && lead.isConverted && <span className={`${PILL} shrink-0 bg-emerald-100 text-emerald-800`}><CheckCircle2 className="h-3 w-3" /> Converted</span>}
                </div>
                <div className={`flex items-center gap-2 text-xs text-slate-500 ${fold ? "max-sm:hidden" : ""}`}>
                  <span className="font-medium">{lead.leadNumber}</span>
                  <span className="h-3 w-px bg-slate-200" aria-hidden />
                  <span className="inline-flex items-center" title={lead.rating ? `Rating ${lead.rating}/5` : "Rate this lead"}>
                    {[1, 2, 3, 4, 5].map((s) => (
                      <button key={s} type="button" onClick={() => setRating(s)} disabled={!isOpen || !access.edit}
                        aria-label={`Set rating ${s} of 5`}
                        className={isOpen ? "p-px hover:scale-110 transition-transform" : "p-px cursor-default"}>
                        <Star className={`h-3.5 w-3.5 ${s <= (lead.rating || 0) ? "fill-amber-400 text-amber-400" : "text-slate-300"}`} />
                      </button>
                    ))}
                  </span>
                </div>
              </div>
              {scrolled && (
                <button type="button" onClick={() => setManualOpen((v) => !v)}
                  aria-expanded={!fold} aria-label={fold ? "Show lead details" : "Hide lead details"}
                  className="sm:hidden ml-auto flex h-9 w-9 shrink-0 items-center justify-center rounded-lg border border-slate-200 bg-white text-slate-600">
                  {fold ? <ChevronDown className="h-4 w-4" /> : <ChevronUp className="h-4 w-4" />}
                </button>
              )}
            </div>

            {/* Actions */}
            <div className={`flex w-full @3xl:w-auto min-w-0 shrink-0 items-center gap-1.5 ${fold ? "max-sm:hidden" : ""}`}>
              {lead.isConverted && lead.convertedToCustomer && (
                <Button asChild variant="outline" className="h-9 rounded-lg border-slate-200 bg-white px-3 font-semibold text-slate-700">
                  <Link to={`/customers/${lead.convertedToCustomer.id}`}>View Customer</Link>
                </Button>
              )}
              {isLost && access.close && (
                <Button variant="outline" onClick={() => setWinBackOpen(true)}
                  className="h-9 rounded-lg border-slate-200 bg-white px-3 font-semibold text-slate-700">
                  <CalendarClock className="w-4 h-4 mr-1.5" /> {lead.winBackDate ? "Change win-back" : "Plan win-back"}
                </Button>
              )}
              {isOpen && access.edit && (
                <Button variant="outline" title="Edit lead" onClick={() => setEditOpen(true)}
                  className="h-9 shrink-0 rounded-lg border-slate-200 bg-white px-3 text-slate-800 font-semibold">
                  <Pencil className="w-4 h-4 @lg:mr-1.5" /> <span className="hidden @lg:inline">Edit</span>
                </Button>
              )}
              {renderPrimary()}
              {isOpen && (
                <DropdownMenu>
                  <DropdownMenuTrigger asChild>
                    <Button variant="outline" size="icon" aria-label="More actions" className="h-9 w-9 shrink-0 rounded-lg border-slate-200 text-slate-600 bg-white">
                      <MoreVertical className="h-4 w-4" />
                    </Button>
                  </DropdownMenuTrigger>
                  <DropdownMenuContent align="end">
                    {access.team && <DropdownMenuItem onSelect={() => setAssignOpen(true)}><Check className="h-4 w-4 mr-2" /> Assign team</DropdownMenuItem>}
                    <DropdownMenuItem onSelect={() => setActiveTab("activity")}><NotebookPen className="h-4 w-4 mr-2" /> Log call / follow-up</DropdownMenuItem>
                    {!lead.isConverted && access.edit && (
                      <DropdownMenuItem onSelect={() => setLaterOpen(true)}>
                        <CalendarClock className="h-4 w-4 mr-2" /> {isParked ? "Change follow-up date" : "Move to Later Follow-ups"}
                      </DropdownMenuItem>
                    )}
                    {isParked && access.edit && <DropdownMenuItem onSelect={backFromLater}><Undo2 className="h-4 w-4 mr-2" /> Move back</DropdownMenuItem>}
                    {isAdmin && <DropdownMenuItem onSelect={() => setActiveTab("tasks")}><CalendarPlus className="h-4 w-4 mr-2" /> Add task</DropdownMenuItem>}
                    {access.convert && <DropdownMenuItem onSelect={() => setConvertOpen(true)}><UserPlus className="h-4 w-4 mr-2" /> Convert to customer only</DropdownMenuItem>}
                    <DropdownMenuSeparator />
                    {access.close && <DropdownMenuItem onSelect={() => setLostOpen(true)} className="text-destructive"><XCircle className="h-4 w-4 mr-2" /> Mark as lost</DropdownMenuItem>}
                    {isAdmin && lead.isConverted && <DropdownMenuItem onSelect={() => setUndoOpen(true)}><RotateCcw className="h-4 w-4 mr-2" /> Undo conversion</DropdownMenuItem>}
                    {access.delete && <DropdownMenuItem onSelect={() => setDeleteOpen(true)} className="text-destructive"><Trash2 className="h-4 w-4 mr-2" /> Delete lead</DropdownMenuItem>}
                  </DropdownMenuContent>
                </DropdownMenu>
              )}
            </div>
          </div>

          {/* Contact chips — one line that scrolls sideways when it doesn't fit, so the header height never grows. */}
          <div className={`mt-2 -mx-1 px-1 flex items-center gap-1.5 overflow-x-auto [scrollbar-width:none] [&::-webkit-scrollbar]:hidden ${fold ? "max-sm:hidden" : ""}`}>
            {phone && (
              <span className="inline-flex shrink-0 items-stretch rounded-lg border border-slate-200 bg-white text-[13px] shadow-sm whitespace-nowrap">
                <a href={`tel:${phone}`} title="Call" className="inline-flex items-center gap-1.5 rounded-l-lg px-2.5 py-1 font-medium text-slate-800 hover:bg-emerald-50/60">
                  <Phone className="h-3.5 w-3.5 text-emerald-700" /> {phone}
                </a>
                {whatsapp && (
                  <a href={waLink(whatsapp)} target="_blank" rel="noreferrer" title="Open WhatsApp chat"
                    className="inline-flex items-center gap-1.5 rounded-r-lg border-l border-slate-200 px-2.5 py-1 font-medium text-emerald-700 hover:bg-emerald-50/60">
                    <MessageCircle className="h-3.5 w-3.5" /> WhatsApp
                  </a>
                )}
              </span>
            )}
            {lead.email && (
              <a href={`mailto:${lead.email}`} className={`${CHIP_SM} hover:border-emerald-300`} title="Email">
                <Mail className="h-3.5 w-3.5 text-sky-600" /> <span className="text-slate-800">{lead.email}</span>
              </a>
            )}
            {isAdmin ? (
              <button type="button" onClick={() => setActiveTab("journey")} title="Assigned to this lead's tasks — open Journey to assign"
                className={`${CHIP_SM} hover:border-emerald-300`}>
                <Users className="h-3.5 w-3.5 text-sky-600" />
                <span className="text-slate-400">Assigned</span>
                <span className="font-semibold text-slate-800">{team.length ? team.map((m) => m.name).join(", ") : "—"}</span>
                <Pencil className="h-3 w-3 text-slate-400" />
              </button>
            ) : team.length > 0 && (
              <span className={CHIP_SM} title={team.map((m) => `${m.name}${m.role ? ` (${m.role})` : ""}`).join(", ")}>
                <Users className="h-3.5 w-3.5 text-sky-600" />
                <span className="text-slate-400">Assigned</span>
                <span className="font-semibold text-slate-800">{team.map((m) => m.name).join(", ")}</span>
              </span>
            )}
            {(manager?.managers.length ?? 0) > 0 && (
              <span className={CHIP_SM} title="Run this lead's quote">
                <UserCheck className="h-3.5 w-3.5 text-emerald-600" />
                <span className="text-slate-400">Lead manager</span>
                {manager!.managers.map((m) => (
                  <span key={m.userId} className="inline-flex items-center gap-1 font-semibold text-slate-800">
                    {m.name}
                    {isAdmin && (
                      <button type="button" title="Remove lead manager" className="text-slate-400 hover:text-rose-600"
                        onClick={() => leadApi.removeLeadManager(lead.id, m.userId).then((r) => setManager(r.data)).catch(() => {})}>×</button>
                    )}
                  </span>
                ))}
              </span>
            )}
            {place && (
              <span className={CHIP_SM} title={mapQuery || place}>
                <MapPin className="h-3.5 w-3.5 text-emerald-700" /> <span className="text-slate-800">{place}</span>
              </span>
            )}
            {location.href && (
              <a href={location.href!}
                target="_blank" rel="noreferrer" title={mapQuery ? `Open in Google Maps: ${mapQuery}` : "Open in Google Maps"}
                className="inline-flex shrink-0 items-center gap-1.5 rounded-lg bg-emerald-800 px-2.5 py-1 text-[13px] font-semibold text-white whitespace-nowrap hover:bg-emerald-900">
                <Navigation className="h-3.5 w-3.5" /> Navigate
              </a>
            )}
          </div>

          {/* How navigation is set — its own line so it is seen without scrolling the chips. */}
          <div className={`mt-1.5 flex flex-wrap items-center gap-1.5 ${fold ? "max-sm:hidden" : ""}`}>
            <LocationMark lead={lead} detail={location.kind === "pin" || location.kind === "link"
              ? [stamp?.setBy, stamp?.setAt && new Date(stamp.setAt).toLocaleDateString("en-IN", { day: "numeric", month: "short" })].filter(Boolean).join(" · ") : ""} />
            {access.edit && (
              <button type="button" onClick={setPin} disabled={pinning} className={`${CHIP_SM} hover:border-emerald-300`}>
                <LocateFixed className={`h-3.5 w-3.5 text-emerald-700 ${pinning ? "animate-pulse" : ""}`} />
                {pinning ? "Getting location…" : location.kind === "pin" ? "Update GPS pin" : "Set GPS pin"}
              </button>
            )}
          </div>

          {/* What they want — its own line so the category / products are never pushed off-screen. */}
          {(enquiry || lead.requirementCategory || products.length > 0 || enquiryDetails(lead).length > 0) && (
            <div className={`mt-1.5 -mx-1 px-1 flex items-center gap-1.5 overflow-x-auto [scrollbar-width:none] [&::-webkit-scrollbar]:hidden ${fold ? "max-sm:hidden" : ""}`}>
              {enquiry && <span className="shrink-0 text-[11px] font-bold uppercase tracking-wide text-slate-500">{enquiryLabel(enquiry) || enquiry}</span>}
              {enquiryDetails(lead).filter((d) => !splitList(lead.requirementCategory).includes(d)).map((d) => (
                <span key={d} className="shrink-0 whitespace-nowrap rounded-lg bg-violet-50 px-2 py-0.5 text-xs font-medium text-violet-700">{d}</span>
              ))}
              {splitList(lead.requirementCategory).map((c) => (
                <span key={c} className="inline-flex shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg bg-amber-50 px-2 py-0.5 text-xs font-semibold text-amber-900 ring-1 ring-amber-200/70">
                  <Tag className="h-3.5 w-3.5 text-amber-700" /> {c}
                </span>
              ))}
              {shownProducts.map((p) => (
                <span key={p} className="inline-flex shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg bg-slate-100 px-2 py-0.5 text-xs text-slate-700">
                  <Package className="h-3.5 w-3.5 text-slate-500" /> {p}
                </span>
              ))}
              {splitList(lead.requirementCategory).length > 0 && (
                <button type="button" onClick={() => setCatalogueOpen(true)} title="Send the website pages of these categories on WhatsApp"
                  className="inline-flex shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg border border-emerald-200 bg-white px-2 py-0.5 text-xs font-semibold text-emerald-700 hover:bg-emerald-50">
                  <MessageCircle className="h-3.5 w-3.5" /> Share catalogue
                </button>
              )}
              {products.length > shownProducts.length && (
                <span className="shrink-0 text-xs font-medium text-slate-400" title={products.slice(shownProducts.length).join(", ")}>
                  +{products.length - shownProducts.length} more
                </span>
              )}
            </div>
          )}
        </div>

        {!isLost && <div className={fold ? "max-sm:hidden" : ""}><LeadJourneyBar journey={journey} onOpen={goToStep} /></div>}

        <div role="tablist" aria-label="Lead sections"
          className="bg-white p-1 border border-slate-100 shadow-[0_1px_3px_rgba(0,0,0,0.04)] rounded-xl flex gap-1 overflow-x-auto [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
          {TAB_ITEMS.map(([value, label, Icon]) => {
            const active = value === activeTab;
            return (
              <button key={value} type="button" role="tab" aria-selected={active} onClick={() => setActiveTab(value)}
                className={`rounded-lg px-3 sm:px-3.5 py-1.5 text-sm font-medium whitespace-nowrap transition-colors flex items-center gap-1.5 shrink-0 ${active ? "bg-emerald-800 text-white shadow-sm" : "text-slate-600 hover:bg-slate-50 hover:text-slate-900"}`}>
                <Icon className="w-4 h-4" /> {label}
              </button>
            );
          })}
        </div>
      </div>

      {/* Scrolling content */}
      <div className="flex-1 overflow-y-auto scroll-smooth" onScroll={onContentScroll}>
        <div className="px-4 sm:px-6 lg:px-8 pt-3 pb-6">
          {isLost && <div className="mb-3"><LostBanner lead={lead} onPlan={access.close ? () => setWinBackOpen(true) : undefined} /></div>}
          {isParked && (
            <div className="mb-3 flex flex-wrap items-center gap-x-3 gap-y-2 rounded-xl border border-orange-200 bg-orange-50 px-3 py-2 text-sm text-orange-900">
              <CalendarClock className="h-4 w-4 shrink-0" />
              <p className="min-w-0 flex-1">
                <span className="font-semibold">Later follow-up{lead.nextFollowUpDate ? ` on ${formatDate(lead.nextFollowUpDate)}` : ""}</span>
                {lead.laterReason ? ` · ${lead.laterReason}` : ""}
              </p>
              <Button size="sm" variant="outline" className="h-8 bg-white" onClick={() => setLaterOpen(true)}>Change date</Button>
              <Button size="sm" variant="outline" className="h-8 bg-white" onClick={backFromLater}>Move back</Button>
            </div>
          )}
          <LaterFollowUpDialog
            target={laterOpen ? { id: lead.id, name: lead.name, followUpDate: lead.nextFollowUpDate, reason: lead.laterReason } : null}
            onClose={() => setLaterOpen(false)} onSaved={fetchLead} />

            <TabsContent value="overview" className="mt-0">
              <OverviewTab lead={lead} users={users} canEdit={isOpen && access.edit} onChanged={fetchLead} />
            </TabsContent>
            <TabsContent value="journey" className="mt-0">
              <SalesJourneyTab
                leadId={id}
                lead={lead}
                users={users}
                journey={journey}
                focusStep={focusStep}
                canEdit={isOpen && access.edit}
                onChanged={() => { fetchLead(); journey.reload(); }}
                onEditRequirement={() => setEditOpen(true)}
              />
            </TabsContent>
            <TabsContent value="tasks" className="mt-0">
              <LeadTasksHub leadId={id} users={users} />
            </TabsContent>
            <TabsContent value="activity" className="mt-0 space-y-4">
              <ActivityTab leadId={id} onChanged={fetchLead} />
              <EntityDailyReports leadId={Number(id)} title="Field Daily Reports for this Lead" />
            </TabsContent>
            <TabsContent value="documents" className="mt-0">
              <DocumentsTab leadId={id} />
            </TabsContent>
            <TabsContent value="timeline" className="mt-0">
              <TimelineTab leadId={id} />
            </TabsContent>
        </div>
      </div>

      {/* Dialogs */}
      <ShareCatalogueDialog open={catalogueOpen} onClose={() => setCatalogueOpen(false)}
        customerName={lead.name || ""} phone={whatsapp || ""} categoryNames={splitList(lead.requirementCategory)} />
      <LeadFormDialog open={editOpen} onOpenChange={setEditOpen} lead={lead} users={users} onSaved={() => fetchLead()} />
      <ConvertLeadDialog open={convertOpen} onOpenChange={setConvertOpen} lead={lead} />
      <AssignDialog open={assignOpen} onOpenChange={setAssignOpen} lead={lead} users={users} onChanged={fetchLead} />
      <DeleteWithRemarkDialog open={undoOpen} title="Undo conversion" subject="Conversion" action="Undo" success="Conversion undone."
        hint="The project made from this lead is removed and the lead goes back to its earlier status."
        onClose={() => setUndoOpen(false)} onConfirm={(remarks) => api.post(`/leads/${lead.id}/undo-conversion`, { remarks })} onDone={fetchLead} />
      <DeleteWithRemarkDialog open={deleteOpen} title="Delete lead" subject="Lead" onClose={() => setDeleteOpen(false)}
        onConfirm={(reason) => leadApi.remove(lead.id, reason)} onDone={() => navigate(isAdmin ? "/leads" : "/employee/leads")} />
      <MarkLostDialog open={lostOpen} onOpenChange={setLostOpen} lead={lead} onChanged={fetchLead} />
      <WinBackDialog open={winBackOpen} onOpenChange={setWinBackOpen} lead={lead} onChanged={fetchLead} />
      <ReopenDialog open={reopenOpen} onOpenChange={setReopenOpen} lead={lead} users={users} onChanged={fetchLead} />
    </Tabs>
  );
}

function AssignDialog({
  open, onOpenChange, lead, users, onChanged,
}: { open: boolean; onOpenChange: (o: boolean) => void; lead: Lead; users: UserSummary[]; onChanged: () => void }) {
  const [role, setRole] = useState("Sales Executive");
  const [userId, setUserId] = useState("");
  const [saving, setSaving] = useState(false);

  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!userId) return;
    setSaving(true);
    leadApi.assign(lead.id, Number(userId), role)
      .then(() => { onOpenChange(false); onChanged(); })
      .catch(console.error)
      .finally(() => setSaving(false));
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-md">
        <DialogHeader><DialogTitle>Assign Team Member</DialogTitle></DialogHeader>
        <form onSubmit={submit} className="space-y-4">
          <SelectField label="Role" value={role} onChange={setRole}
            options={["Sales Executive", "Designer", "Engineer", "Project Manager"]} allowEmpty={false} />
          <div className="space-y-1.5">
            <label className="text-sm font-medium">Employee</label>
            <select className={selectClass} required value={userId} onChange={(e) => setUserId(e.target.value)}>
              <option value="">Select employee...</option>
              {users.map((u) => <option key={u.id} value={u.id}>{u.name} ({u.email})</option>)}
            </select>
          </div>
          <div className="flex justify-end gap-2 pt-2 border-t">
            <Button type="button" variant="outline" onClick={() => onOpenChange(false)}>Cancel</Button>
            <Button type="submit" disabled={saving || !userId}>{saving ? "Assigning..." : "Assign"}</Button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  );
}

function MarkLostDialog({
  open, onOpenChange, lead, onChanged,
}: { open: boolean; onOpenChange: (o: boolean) => void; lead: Lead; onChanged: () => void }) {
  const [reason, setReason] = useState("");
  const [competitor, setCompetitor] = useState("");
  const [feedback, setFeedback] = useState("");
  const [winBackDate, setWinBackDate] = useState("");
  const [winBackNote, setWinBackNote] = useState("");
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    if (open) { setReason(""); setCompetitor(""); setFeedback(""); setWinBackDate(""); setWinBackNote(""); }
  }, [open]);

  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    setSaving(true);
    leadApi.markLost(lead.id, {
      reason, competitor: competitor || undefined, feedback: feedback || undefined,
      winBackDate: winBackDate || undefined, winBackNote: winBackDate && winBackNote ? winBackNote : undefined,
    })
      .then(() => {
        toast.success(winBackDate ? `Marked lost · win-back on ${formatDate(winBackDate)}` : "Lead marked as lost");
        onOpenChange(false); onChanged();
      })
      .catch((err) => toast.error(err?.response?.data?.message || "Couldn't mark the lead as lost."))
      .finally(() => setSaving(false));
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-md">
        <DialogHeader><DialogTitle>Mark Lead as Lost</DialogTitle></DialogHeader>
        <form onSubmit={submit} className="space-y-4">
          <SelectField label="Reason" value={reason} onChange={setReason} required
            options={["Budget too high", "Chose competitor", "Project postponed", "Not reachable", "Requirement dropped", "Location not serviceable", "Other"]} />
          <div className="space-y-1.5">
            <label className="text-sm font-medium">Competitor (if any)</label>
            <BaseInput className="w-full h-10 rounded-md border border-input bg-background px-3 py-2 text-sm"
              value={competitor} onChange={(e) => setCompetitor(e.target.value)} />
          </div>
          <TextAreaField label="Customer Feedback" value={feedback} onChange={setFeedback} />
          <div className="rounded-lg border bg-muted/30 p-3 space-y-2">
            <div className="text-sm font-medium">Try again later? <span className="font-normal text-muted-foreground">(optional)</span></div>
            <WinBackPicker date={winBackDate} onDate={setWinBackDate} allowNone />
            {winBackDate && (
              <BaseInput className="w-full h-10 rounded-md border border-input bg-background px-3 py-2 text-sm"
                maxLength={500} placeholder="What to try next time (e.g. new budget range, festive offer)"
                value={winBackNote} onChange={(e) => setWinBackNote(e.target.value)} />
            )}
          </div>
          <div className="flex justify-end gap-2 pt-2 border-t">
            <Button type="button" variant="outline" onClick={() => onOpenChange(false)}>Cancel</Button>
            <Button type="submit" variant="destructive" disabled={saving || !reason}>
              {saving ? "Saving..." : "Mark as Lost"}
            </Button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  );
}

// ---------------------------------------------------------------------------------------------------
// Lost lead: summary banner, win-back planning and reopen.
// ---------------------------------------------------------------------------------------------------

const isoDay = (d: Date) =>
  `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
const monthsFromToday = (m: number) => { const d = new Date(); d.setMonth(d.getMonth() + m); return isoDay(d); };
const daysUntil = (iso: string) =>
  Math.round((new Date(iso + "T00:00:00").getTime() - new Date(isoDay(new Date()) + "T00:00:00").getTime()) / 86400000);

const WIN_BACK_PRESETS: [string, number][] = [["1 month", 1], ["3 months", 3], ["6 months", 6], ["1 year", 12]];

/** Quick win-back presets plus a date field. `allowNone` adds a "Not now" chip that clears the date. */
function WinBackPicker({ date, onDate, allowNone }: { date: string; onDate: (d: string) => void; allowNone?: boolean }) {
  const chip = (active: boolean) =>
    `px-3 py-1 rounded-full text-xs font-medium border transition-colors ${active ? "bg-primary text-primary-foreground border-primary" : "bg-background hover:bg-accent"}`;
  return (
    <div className="space-y-2">
      <div className="flex flex-wrap gap-1.5">
        {allowNone && <button type="button" className={chip(!date)} onClick={() => onDate("")}>Not now</button>}
        {WIN_BACK_PRESETS.map(([label, m]) => {
          const v = monthsFromToday(m);
          return <button key={label} type="button" className={chip(date === v)} onClick={() => onDate(v)}>In {label}</button>;
        })}
      </div>
      <BaseInput type="date" min={isoDay(new Date())} value={date} onChange={(e) => onDate(e.target.value)}
        className="w-full h-10 rounded-md border border-input bg-background px-3 py-2 text-sm" />
    </div>
  );
}

function LostBanner({ lead, onPlan }: { lead: Lead; onPlan?: () => void }) {
  const days = lead.winBackDate ? daysUntil(lead.winBackDate) : null;
  return (
    <div className="rounded-2xl border border-red-200 bg-red-50/60 p-4 flex flex-wrap items-start justify-between gap-3">
      <div className="flex items-start gap-3 min-w-0">
        <div className="h-10 w-10 rounded-xl bg-red-100 text-red-600 grid place-items-center shrink-0">
          <XCircle className="h-5 w-5" />
        </div>
        <div className="min-w-0 text-sm">
          <div className="font-semibold text-red-700">Lost{lead.lostReason ? ` · ${lead.lostReason}` : ""}</div>
          {lead.competitor && <div className="text-muted-foreground">Went with: {lead.competitor}</div>}
          {lead.customerFeedback && <div className="text-muted-foreground italic">"{lead.customerFeedback}"</div>}
          {lead.canReopen === false && <div className="text-xs text-muted-foreground mt-1">This lead is marked as not reopenable.</div>}
        </div>
      </div>
      <button type="button" onClick={onPlan}
        className="text-left rounded-xl border bg-card px-3 py-2 hover:bg-accent transition-colors min-w-[200px]">
        <div className="text-xs text-muted-foreground flex items-center gap-1"><CalendarClock className="h-3.5 w-3.5" /> Win-back</div>
        {lead.winBackDate && days != null ? (
          <>
            <div className="font-semibold">{formatDate(lead.winBackDate)}</div>
            <div className={`text-xs ${days <= 0 ? "text-emerald-600 font-medium" : "text-muted-foreground"}`}>
              {days < 0 ? "Due — try them again now" : days === 0 ? "Due today" : `in ${days} day${days === 1 ? "" : "s"}`}
            </div>
            {lead.winBackNote && <div className="text-xs text-muted-foreground truncate max-w-[260px]">{lead.winBackNote}</div>}
          </>
        ) : (
          <div className="font-medium text-muted-foreground">Not planned — set a date</div>
        )}
      </button>
    </div>
  );
}

function WinBackDialog({
  open, onOpenChange, lead, onChanged,
}: { open: boolean; onOpenChange: (o: boolean) => void; lead: Lead; onChanged: () => void }) {
  const [date, setDate] = useState("");
  const [note, setNote] = useState("");
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    if (open) { setDate(lead.winBackDate || monthsFromToday(3)); setNote(lead.winBackNote || ""); }
  }, [open, lead.winBackDate, lead.winBackNote]);

  const save = (clear: boolean) => {
    setSaving(true);
    leadApi.scheduleWinBack(lead.id, clear ? {} : { date, note: note || undefined })
      .then(() => {
        toast.success(clear ? "Win-back plan cleared" : `Win-back reminder set for ${formatDate(date)}`);
        onOpenChange(false); onChanged();
      })
      .catch((err) => toast.error(err?.response?.data?.message || "Couldn't save the win-back plan."))
      .finally(() => setSaving(false));
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-md">
        <DialogHeader><DialogTitle>Plan Win-back</DialogTitle></DialogHeader>
        <form onSubmit={(e) => { e.preventDefault(); if (date) save(false); }} className="space-y-4">
          <p className="text-sm text-muted-foreground">
            Pick when to try {lead.name} again. A reminder task is created for that day and the sales executive is notified.
          </p>
          <WinBackPicker date={date} onDate={setDate} />
          <div className="space-y-1.5">
            <label className="text-sm font-medium">What to try</label>
            <BaseInput className="w-full h-10 rounded-md border border-input bg-background px-3 py-2 text-sm"
              maxLength={500} placeholder="e.g. offer the new budget range" value={note} onChange={(e) => setNote(e.target.value)} />
          </div>
          <div className="flex items-center justify-between gap-2 pt-2 border-t">
            {lead.winBackDate
              ? <Button type="button" variant="ghost" className="text-destructive" disabled={saving} onClick={() => save(true)}>Clear plan</Button>
              : <span />}
            <div className="flex gap-2">
              <Button type="button" variant="outline" onClick={() => onOpenChange(false)}>Cancel</Button>
              <Button type="submit" disabled={saving || !date}>{saving ? "Saving..." : "Set Reminder"}</Button>
            </div>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  );
}

const REOPEN_STATUSES = LEAD_STATUSES.filter((st) => !["Lost", "Cancelled", "Completed"].includes(st));

function ReopenDialog({
  open, onOpenChange, lead, users, onChanged,
}: { open: boolean; onOpenChange: (o: boolean) => void; lead: Lead; users: UserSummary[]; onChanged: () => void }) {
  const [status, setStatus] = useState("");
  const [remarks, setRemarks] = useState("");
  const [assigneeId, setAssigneeId] = useState("");
  const [followUpDate, setFollowUpDate] = useState("");
  const [saving, setSaving] = useState(false);
  const currentExec = lead.assignedSalesExecutive?.id;

  useEffect(() => {
    if (open) {
      setStatus(""); setRemarks("");
      setAssigneeId(currentExec ? String(currentExec) : "");
      const t = new Date(); t.setDate(t.getDate() + 1); setFollowUpDate(isoDay(t));
    }
  }, [open, currentExec]);

  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    setSaving(true);
    leadApi.reopen(lead.id, {
      status: status || undefined,
      remarks,
      assigneeId: assigneeId && Number(assigneeId) !== currentExec ? Number(assigneeId) : undefined,
      followUpDate: followUpDate || undefined,
    })
      .then(() => { toast.success("Lead reopened — back in the pipeline"); onOpenChange(false); onChanged(); })
      .catch((err) => toast.error(err?.response?.data?.message || "Couldn't reopen the lead."))
      .finally(() => setSaving(false));
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-md">
        <DialogHeader><DialogTitle>Reopen Lead</DialogTitle></DialogHeader>
        <form onSubmit={submit} className="space-y-4">
          <TextAreaField label="Why reopen? *" value={remarks} onChange={setRemarks} />
          <div className="space-y-1.5">
            <label className="text-sm font-medium">Move to</label>
            <select className={selectClass} value={status} onChange={(e) => setStatus(e.target.value)}>
              <option value="">Where it left off (status before it was lost)</option>
              {REOPEN_STATUSES.map((st) => <option key={st} value={st}>{st}</option>)}
            </select>
          </div>
          <div className="space-y-1.5">
            <label className="text-sm font-medium">Sales executive</label>
            <select className={selectClass} value={assigneeId} onChange={(e) => setAssigneeId(e.target.value)}>
              <option value="">Keep as is</option>
              {users.map((u) => <option key={u.id} value={u.id}>{u.name}</option>)}
            </select>
          </div>
          <div className="space-y-1.5">
            <label className="text-sm font-medium">Next follow-up</label>
            <BaseInput type="date" min={isoDay(new Date())} value={followUpDate} onChange={(e) => setFollowUpDate(e.target.value)}
              className="w-full h-10 rounded-md border border-input bg-background px-3 py-2 text-sm" />
            <p className="text-xs text-muted-foreground">A follow-up reminder is created for this day. Leave empty to skip.</p>
          </div>
          <div className="flex justify-end gap-2 pt-2 border-t">
            <Button type="button" variant="outline" onClick={() => onOpenChange(false)}>Cancel</Button>
            <Button type="submit" disabled={saving || !remarks.trim()}>
              <RotateCcw className="mr-2 h-4 w-4" /> {saving ? "Reopening..." : "Reopen Lead"}
            </Button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  );
}

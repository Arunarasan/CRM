// Central constants + types for the Lead Management module.
// Mirrors backend com.arudra.crm.util.LeadWorkflow.

export const LEAD_SOURCES = [
  "Walk-in", "Phone Call", "WhatsApp", "Website", "Facebook", "Instagram",
  "Google", "Referral", "Existing Customer", "Exhibition", "Email", "Other",
];

export const LEAD_TYPES = [
  "Residential", "Commercial", "Office", "Villa", "Apartment", "Modular Kitchen",
  "Wardrobe", "Renovation", "False Ceiling", "Wood Work", "Interior Decoration", "Other",
];

export const LEAD_STATUSES = [
  "New", "Contacted", "Follow-up", "Interested",
  "Site Visit Scheduled", "Site Visit Completed",
  "Measurement Scheduled", "Measurement Completed",
  "Quotation Preparing", "Quotation Sent", "Quotation Revised",
  "Quotation Approved", "Quotation Rejected",
  "Negotiation", "Project Confirmed", "Project Started",
  "On Hold", "Lost", "Cancelled", "Completed",
];

export const LEAD_STAGES = [
  "New Lead", "First Contact", "Requirement Discussion", "Follow-up",
  "Site Visit", "Measurement", "Quotation", "Negotiation", "Approval", "Project",
];

export const TEMPERATURES = ["Hot", "Warm", "Cold"];
export const PRIORITIES = ["Low", "Medium", "High", "Urgent"];

// What a lead is enquiring about — drives which requirement picker the create form shows.
export const ENQUIRY_TYPES = [
  { value: "PRODUCT", label: "Product" },
  { value: "SERVICE", label: "Service" },
  { value: "OTHER", label: "Others" },
] as const;

// Who referred a lead when Lead Source = "Referral".
export const REFERRAL_TYPES = ["Existing Customer", "Employee", "Other"];

export const TASK_TYPES = [
  "Call Customer", "Site Visit", "Measurement", "Design", "Quotation", "Reminder", "Meeting",
];

export const DOCUMENT_CATEGORIES = [
  "Property Images", "Reference Images", "Floor Plans", "Customer Documents",
  "Site Photos", "Voice Notes", "Videos", "Agreements", "Other",
];

export const COMMUNICATION_TYPES = [
  "Phone Call", "WhatsApp", "Email", "Meeting", "Office Visit", "Site Visit", "SMS", "Video Call",
];

export const CONSTRUCTION_STATUSES = [
  "Not Started", "Under Construction", "Structure Ready", "Plastering Done",
  "Flooring Done", "Ready to Move", "Occupied", "Renovation",
];

/** Kanban board: dropping a card into a column applies this status. */
/** Pipeline columns move automatically with the lead's work; only Lost is a manual drop target. */
export const BOARD_DROP_STATUS: Record<string, string> = {
  "Lost": "Lost",
};

export const TEMPERATURE_STYLES: Record<string, string> = {
  Hot: "bg-red-100 text-red-700",
  Warm: "bg-amber-100 text-amber-700",
  Cold: "bg-emerald-100 text-emerald-700",
};

export const PRIORITY_STYLES: Record<string, string> = {
  Urgent: "bg-red-100 text-red-700",
  High: "bg-orange-100 text-orange-700",
  Medium: "bg-emerald-100 text-emerald-700",
  Low: "bg-slate-100 text-slate-600",
};

export const STATUS_STYLES: Record<string, string> = {
  "New": "bg-emerald-100 text-emerald-700",
  "Contacted": "bg-emerald-100 text-emerald-700",
  "Follow-up": "bg-violet-100 text-violet-700",
  "Interested": "bg-purple-100 text-purple-700",
  "Site Visit Scheduled": "bg-cyan-100 text-cyan-700",
  "Site Visit Completed": "bg-cyan-100 text-cyan-800",
  "Measurement Scheduled": "bg-teal-100 text-teal-700",
  "Measurement Completed": "bg-teal-100 text-teal-800",
  "Quotation Preparing": "bg-amber-100 text-amber-700",
  "Quotation Sent": "bg-amber-100 text-amber-800",
  "Quotation Revised": "bg-yellow-100 text-yellow-800",
  "Quotation Approved": "bg-lime-100 text-lime-700",
  "Quotation Rejected": "bg-rose-100 text-rose-700",
  "Negotiation": "bg-orange-100 text-orange-700",
  "Project Confirmed": "bg-green-100 text-green-700",
  "Project Started": "bg-emerald-100 text-emerald-700",
  "On Hold": "bg-slate-100 text-slate-600",
  "Lost": "bg-red-100 text-red-700",
  "Cancelled": "bg-slate-200 text-slate-600",
  "Completed": "bg-green-100 text-green-800",
};

export function statusStyle(status?: string) {
  return STATUS_STYLES[status || ""] || "bg-muted text-muted-foreground";
}

export const STAGE_STYLES: Record<string, string> = {
  "New Lead": "bg-emerald-100 text-emerald-700",
  "First Contact": "bg-emerald-100 text-emerald-700",
  "Requirement Discussion": "bg-violet-100 text-violet-700",
  "Follow-up": "bg-purple-100 text-purple-700",
  "Site Visit": "bg-cyan-100 text-cyan-700",
  "Measurement": "bg-teal-100 text-teal-700",
  "Quotation": "bg-amber-100 text-amber-700",
  "Negotiation": "bg-orange-100 text-orange-700",
  "Approval": "bg-lime-100 text-lime-700",
  "Project": "bg-green-100 text-green-700",
};

export function stageStyle(stage?: string) {
  return STAGE_STYLES[stage || ""] || statusStyle(stage);
}

/** Two-letter initials from a display name, e.g. "Arun Kumar" -> "AK". */
export function initials(name?: string) {
  if (!name) return "?";
  const parts = name.trim().split(/\s+/);
  const first = parts[0]?.[0] || "";
  const last = parts.length > 1 ? parts[parts.length - 1][0] : "";
  return (first + last).toUpperCase() || "?";
}

/** Deterministic soft avatar color from a name, so each owner keeps one hue. */
const AVATAR_COLORS = [
  "bg-emerald-100 text-emerald-700", "bg-emerald-100 text-emerald-700",
  "bg-amber-100 text-amber-700", "bg-violet-100 text-violet-700",
  "bg-rose-100 text-rose-700", "bg-cyan-100 text-cyan-700",
  "bg-emerald-100 text-emerald-700", "bg-teal-100 text-teal-700",
];
export function avatarColor(name?: string) {
  if (!name) return "bg-muted text-muted-foreground";
  let hash = 0;
  for (let i = 0; i < name.length; i++) hash = name.charCodeAt(i) + ((hash << 5) - hash);
  return AVATAR_COLORS[Math.abs(hash) % AVATAR_COLORS.length];
}

/** Short human relative time, e.g. "Just now", "10 mins ago", "Yesterday", "2 days ago". */
export function relativeTime(value?: string | null) {
  if (!value) return "—";
  const then = new Date(value).getTime();
  if (Number.isNaN(then)) return "—";
  const diff = Date.now() - then;
  const mins = Math.floor(diff / 60000);
  if (mins < 1) return "Just now";
  if (mins < 60) return `${mins} min${mins === 1 ? "" : "s"} ago`;
  const hours = Math.floor(mins / 60);
  if (hours < 24) return `${hours} hour${hours === 1 ? "" : "s"} ago`;
  const days = Math.floor(hours / 24);
  if (days === 1) return "Yesterday";
  if (days < 7) return `${days} days ago`;
  return formatDate(value);
}

/** Tone for a next-follow-up date: overdue (red), today (green), upcoming (muted). */
export function followUpTone(value?: string | null, time?: string | null): { label: string; className: string } {
  if (!value) return { label: "—", className: "text-muted-foreground" };
  const d = new Date(value);
  if (Number.isNaN(d.getTime())) return { label: "—", className: "text-muted-foreground" };
  const today = new Date();
  const startOfToday = new Date(today.getFullYear(), today.getMonth(), today.getDate());
  const startOfDate = new Date(d.getFullYear(), d.getMonth(), d.getDate());
  const dayDiff = Math.round((startOfDate.getTime() - startOfToday.getTime()) / 86400000);
  const at = formatTime(time) ? `, ${formatTime(time)}` : "";
  if (dayDiff < 0) return { label: formatDate(value) + at, className: "text-red-600 font-medium" };
  if (dayDiff === 0) return { label: "Today" + at, className: "text-green-600 font-semibold" };
  if (dayDiff === 1) return { label: "Tomorrow" + at, className: "text-emerald-600 font-medium" };
  return { label: formatDate(value) + at, className: "text-foreground" };
}

export function formatINR(value?: number | null) {
  if (value === null || value === undefined) return "—";
  return "₹" + Number(value).toLocaleString("en-IN");
}

export function formatDate(value?: string | null) {
  if (!value) return "—";
  return new Date(value).toLocaleDateString("en-IN", { day: "2-digit", month: "short", year: "numeric" });
}

/** "10:30" / "10:30:00" → "10:30 AM". */
export function formatTime(value?: string | null) {
  if (!value) return "";
  const [h, m] = value.split(":").map(Number);
  if (Number.isNaN(h)) return "";
  return `${((h + 11) % 12) + 1}:${String(m || 0).padStart(2, "0")} ${h < 12 ? "AM" : "PM"}`;
}

/** Follow-up as "05 Oct 2026, 10:30 AM" (date only when no time was set). */
export function formatFollowUp(date?: string | null, time?: string | null) {
  if (!date) return "—";
  const t = formatTime(time);
  return t ? `${formatDate(date)}, ${t}` : formatDate(date);
}

export function formatDateTime(value?: string | null) {
  if (!value) return "—";
  return new Date(value).toLocaleString("en-IN", {
    day: "2-digit", month: "short", year: "numeric", hour: "2-digit", minute: "2-digit",
  });
}

// ---------------------------------------------------------------------------
// Types
// ---------------------------------------------------------------------------

export interface UserSummary {
  id: number;
  name: string;
  email: string;
  roles: string[];
}

export interface Lead {
  id: number;
  leadNumber: string;
  name: string;
  leadType?: string;
  leadSource?: string;
  priority?: string;
  status: string;
  stage?: string;
  leadTemperature?: string;
  rating?: number; // manual 1-5 star quality rating
  companyName?: string;
  contactPerson?: string;
  mobileNumber: string;
  alternateMobile?: string;
  whatsappNumber?: string;
  email?: string;
  gstNumber?: string;
  address?: string;
  city?: string;
  district?: string;
  state?: string;
  pincode?: string;
  googleMapLocation?: string;
  locationSetAt?: string;
  propertyType?: string;
  propertyName?: string;
  siteAddress?: string;
  landmark?: string;
  floorCount?: number;
  areaSqft?: number;
  expectedWorkArea?: number;
  currentConstructionStage?: string;
  requirementCategory?: string;
  requirementProduct?: string;
  enquiryType?: string; // "PRODUCT" | "SERVICE" | "OTHER"
  requirementService?: string; // website service names, comma-separated
  requirementOther?: string; // free-text enquiry when enquiryType = OTHER
  projectDescription?: string;
  customerRequirements?: string;
  preferredDesignStyle?: string;
  preferredMaterial?: string;
  preferredColorTheme?: string;
  preferredCompletionDate?: string;
  estimatedDuration?: string;
  roomsRequired?: string;
  reqKitchen?: boolean;
  reqWardrobe?: boolean;
  reqTvUnit?: boolean;
  reqFalseCeiling?: boolean;
  reqPainting?: boolean;
  reqFlooring?: boolean;
  reqElectrical?: boolean;
  reqPlumbing?: boolean;
  reqWoodFinish?: boolean;
  specialRequests?: string;
  estimatedBudget?: number;
  minimumBudget?: number;
  maximumBudget?: number;
  expectedProjectValue?: number;
  paymentPreference?: string;
  expectedStartDate?: string;
  expectedEndDate?: string;
  quotationCreated?: boolean;
  quotationNumber?: string;
  quotationAmount?: number;
  quotationStatus?: string;
  assignedSalesExecutive?: UserSummary;
  assignedDesigner?: UserSummary;
  assignedEngineer?: UserSummary;
  projectManager?: UserSummary;
  team?: { userId?: number; name?: string; role?: string }[]; // list only: everyone working on the lead
  leadOwner?: UserSummary; // who created/owns the lead (set when a field employee submits one)
  // Referral (captured at creation when leadSource === "Referral")
  referralType?: string; // "Existing Customer" | "Employee" | "Other"
  referredByCustomer?: { id: number; name?: string };
  referredByEmployee?: UserSummary;
  referrerName?: string;
  referrerContact?: string;
  referralNotes?: string;
  nextFollowUpDate?: string;
  nextFollowUpTime?: string;
  lastFollowUp?: string;
  lastContactAt?: string;
  followUpCount?: number;
  isConverted: boolean;
  /** Set while the lead is parked under Later Follow-ups. */
  laterSince?: string | null;
  laterReason?: string | null;
  /** Computed on the list: which stage card the lead sits in. */
  journeyStage?: JourneyStage;
  /** In Quote Building with an approved quote — not converted to a project yet. */
  quoteApproved?: boolean;
  /** List only: the newest timeline event — shown as "Current Activity". */
  lastActivity?: { at?: string | null; title?: string | null; category?: string | null; actorName?: string | null } | null;
  convertedToCustomer?: { id: number; name?: string };
  convertedToProject?: { id: number; projectName?: string };
  convertedDate?: string;
  lostReason?: string;
  competitor?: string;
  customerFeedback?: string;
  canReopen?: boolean;
  winBackDate?: string;
  winBackNote?: string;
  createdAt?: string;
  updatedAt?: string;
  createdBy?: string;
  updatedBy?: string;
}

// Who added a lead — resolved for field/employee-portal leads (name + employee code/designation).
export interface LeadCreator {
  source?: string;
  userId?: number;
  employeeId?: number;
  name?: string;
  email?: string;
  employeeCode?: string;
  designation?: string;
  fromEmployeePortal?: boolean;
}

export interface LeadCard {
  id: number;
  leadNumber: string;
  name: string;
  companyName?: string;
  mobileNumber?: string;
  city?: string;
  leadSource?: string;
  leadType?: string;
  status: string;
  stage?: string;
  priority?: string;
  leadTemperature?: string;
  estimatedBudget?: number;
  nextFollowUpDate?: string;
  nextFollowUpTime?: string;
  lastContactAt?: string;
  createdAt?: string;
  assignedToId?: number;
  assignedToName?: string;
  isConverted?: boolean;
  laterReason?: string | null;
}

export interface BoardColumn {
  key: string;
  count: number;
  totalValue: number;
  leads: LeadCard[];
}

export interface DashboardMetrics {
  totalLeads: number;
  todayLeads: number;
  weekLeads: number;
  monthLeads: number;
  newLeads: number;
  contactedLeads: number;
  interestedLeads: number;
  hotLeads: number;
  warmLeads: number;
  coldLeads: number;
  convertedLeads: number;
  lostLeads: number;
  pendingFollowups: number;
  todaysFollowups: number;
  todaySiteVisits: number;
  todayMeasurements: number;
  quotationPending: number;
  /** Lead journey stage -> count: REQUIREMENT, COLLECTED, QUOTE, LATER, PROJECT, COMPLETED, LOST. */
  journeyStages?: Record<"REQUIREMENT" | "COLLECTED" | "QUOTE" | "LATER" | "PROJECT" | "COMPLETED" | "LOST", number>;
  conversionRate: string;
}

/** Time-boxed lead stats for the Leads page's time-frame partitions. */
export interface LeadPeriodStats {
  entered: number;
  converted: number;
  lost: number;
  inProgress: number;
  conversionRate: string;       // e.g. "42.5%"
  conversionRatePercent: number; // e.g. 42.5
}

export type JourneyStage = "REQUIREMENT" | "COLLECTED" | "QUOTE" | "LATER" | "PROJECT" | "COMPLETED" | "LOST";

/** Label + pill colours for each journey stage — matches the Leads page stage cards. */
export const JOURNEY_STAGE_META: Record<JourneyStage, { label: string; className: string }> = {
  REQUIREMENT: { label: "New", className: "bg-violet-100 text-violet-700" },
  COLLECTED: { label: "Requirement Collected", className: "bg-blue-100 text-blue-700" },
  QUOTE: { label: "Quote Building", className: "bg-amber-100 text-amber-800" },
  LATER: { label: "Later Follow-ups", className: "bg-orange-100 text-orange-800" },
  PROJECT: { label: "Active Project", className: "bg-cyan-100 text-cyan-700" },
  COMPLETED: { label: "Project Completed", className: "bg-green-100 text-green-700" },
  LOST: { label: "Lost", className: "bg-rose-100 text-rose-700" },
};

export interface LeadFilters {
  status: string;
  stage: string;
  source: string;
  leadType: string;
  priority: string;
  temperature: string;
  assignedEmployeeId: string;
  isConverted: string;
  budgetMin: string;
  budgetMax: string;
  dateFrom: string;
  dateTo: string;
  followUpDue: string;
  enquiryType: string; // PRODUCT | SERVICE | OTHER
  category: string;    // requirementCategory
  product: string;     // one entry of requirementProduct
  service: string;     // one entry of requirementService
  journeyStage: string; // REQUIREMENT | COLLECTED | QUOTE | LATER | PROJECT | COMPLETED | LOST, or comma-joined — the stage cards
  noGpsPin: string;    // "true" = only leads without a GPS pin
  categoryGroup: string; // CategoryGroupKey from leads/enquiry — expanded to categoryIn/NotIn for the API
}

export const EMPTY_FILTERS: LeadFilters = {
  status: "", stage: "", source: "", leadType: "", priority: "", temperature: "",
  assignedEmployeeId: "", isConverted: "", budgetMin: "", budgetMax: "", dateFrom: "", dateTo: "",
  followUpDue: "", enquiryType: "", category: "", product: "", service: "", categoryGroup: "", journeyStage: "", noGpsPin: "",
};

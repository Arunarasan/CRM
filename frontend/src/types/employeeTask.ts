// Central types for the mobile Employee Task & Work Execution module.
// Mirrors backend com.arudra.crm.service.EmployeeTaskService's compact Map responses —
// intentionally loose (mostly optional fields) since the backend returns hand-built Maps, not DTOs.

export type TaskStatus =
  | 'PENDING' | 'ACCEPTED' | 'IN_PROGRESS' | 'PAUSED' | 'WAITING_MATERIAL'
  | 'WAITING_APPROVAL' | 'COMPLETED' | 'REJECTED' | 'REWORK' | 'CANCELLED';

export type AssignmentStatus =
  | 'ASSIGNED' | 'ACCEPTED' | 'IN_PROGRESS' | 'PAUSED' | 'WAITING_MATERIAL'
  | 'COMPLETED' | 'REJECTED' | 'REWORK' | 'CANCELLED';

export type IssueType =
  | 'MATERIAL_SHORTAGE' | 'CUSTOMER_CHANGE' | 'MEASUREMENT_ISSUE'
  | 'SITE_ISSUE' | 'DELAY' | 'SAFETY_ISSUE';

export type MediaType = 'PHOTO' | 'VIDEO' | 'VOICE';

export type DueState = 'ON_TRACK' | 'DUE_SOON' | 'OVERDUE';

export interface TaskCard {
  id: number;
  taskName: string;
  project: { id: number; name: string } | null;
  room: string | null;
  floor: string | null;
  itemName: string | null;
  priority: string;
  status: TaskStatus;
  dueDate: string | null;
  dueState?: DueState;
  progressPercent: number | null;
  assignedEmployees: string[];
  myAssignmentStatus?: AssignmentStatus;
  /** Server-decided: ACTIVE | SUBMITTED (waiting for the office) | DONE | CANCELLED. */
  lifecycle?: 'ACTIVE' | 'SUBMITTED' | 'DONE' | 'CANCELLED';
  pickedBy?: string[]; // pool cards: colleagues who already took this shared task (it stays open to join)
  canPick?: boolean; // set on pool cards — false when the viewer is not clocked in
  dataEntry?: boolean; // quick data-entry lead task
  holdExpiresAt?: string | null; // ISO time this held data-entry task auto-releases (countdown)
  customer?: string | null; // customer/lead name behind the task
  location?: string | null; // compact site location (address/city)
  assignmentType?: 'SINGLE_EMPLOYEE' | 'MULTIPLE_EMPLOYEES' | 'TEAM' | null;
  category?: string | null; // origin lane code: LEAD | PROJECT | FIELD_WORK | STITCHING | INSTALLATION | ENQUIRY | OTHER
  categoryLabel?: string | null; // human label for the lane
  workStage?: 'EXECUTION' | 'READY_TO_FIT' | 'COMPLETED' | null; // project lane: stage of the whole project
  taskTypeCode?: string | null; // template code, e.g. TT_COLLECT_REQUIREMENT / TT_VISIT_MEASURE
  journeyStage?: 'REQUIREMENT' | 'COLLECTED' | 'QUOTE' | 'LATER' | 'PROJECT' | 'COMPLETED' | 'LOST' | null; // lead tasks: the office's lead stage
  enquiryType?: string | null; // lead tasks: PRODUCT | SERVICE | OTHER
  leadId?: number | null; // lead behind a lead task — the Leads tab folds a lead's tasks into one card
  officeAssignedOn?: string | null; // yyyy-mm-dd the office assigned it to me; null if I picked it
  requirementCategory?: string | null; // lead tasks: comma-separated catalog categories ("Mosquito Net")
  requirementProduct?: string | null; // lead tasks: comma-separated catalog products ("Door Type")
  leadRating?: number | null; // lead's 1-5 star quality rating (ranking input)
  createdAt?: string | null; // when the task was raised ("new lead" ranking input)
  completedDate?: string | null; // yyyy-mm-dd the task was approved/closed
  closedByOffice?: boolean; // completed by the office on the employee's behalf
  /** Orders lane — a stitching / making task's order, summarised for the card. */
  order?: OrderCardInfo | null;
  /** Orders lane — an installation task's orders. */
  installOrder?: InstallOrderInfo | null;
}

/** Order flow on the shop floor: Order → Process → Completed → Delivered. */
export type OrderStep = 'ORDER' | 'PROCESS' | 'COMPLETED' | 'DELIVERED' | 'CANCELLED';

export interface OrderCardInfo {
  id: number;
  code: string;
  bundleNo?: number | null;
  bundleTotal?: number | null;
  status: OrderStep;
  nextStatus?: OrderStep | null;
  workType?: string | null; // STITCHING | MAKING | FITTING | OTHER
  customerName?: string | null;
  itemCount: number;
  totalQuantity?: number | null;
}

/** A stitching / making task's order in full (items with work specs, history). */
export interface OrderView extends OrderCardInfo {
  customerPhone?: string | null;
  dueDate?: string | null;
  overdue?: boolean;
  priority?: string | null;
  handoverMode?: string | null; // PICKUP | DELIVERY | INSTALL
  rackLocation?: string | null;
  notes?: string | null;
  invoiceNumber?: string | null;
  createdAt?: string | null;
  balanceDue?: number | null;
  items: {
    id: number;
    description: string | null;
    quantity: number | null;
    unit: string | null;
    workSpec: string | null; // JSON text
    notes: string | null;
    photoUrls: string | null; // comma-separated
    productImageUrl?: string | null;
    done: boolean;
    progress?: number; // 0-100
    ready?: boolean;
    deliveredAt?: string | null;
  }[];
  /** Undelivered products in the bill's other orders. */
  otherPendingOnBill?: number;
  events: { id: number; fromStatus: string | null; toStatus: string | null; userName: string | null; note: string | null; photoUrl: string | null; audioUrl?: string | null; at: string }[];
  siblings?: { id: number; code: string; bundleNo: number | null; status: string }[];
}

export interface TimeLogSummary {
  id: number;
  taskId: number | null;
  taskName: string | null;
  employeeName: string | null;
  workDate: string | null;
  startedAt: string | null;
  pausedAt: string | null;
  completedAt: string | null;
  running: boolean;
  workingTimeMinutes: number;
  status: 'DRAFT' | 'SUBMITTED' | 'APPROVED' | 'REJECTED';
  remarks: string | null;
  approvedBy: string | null;
}

export interface Timesheet {
  from: string;
  to: string;
  logs: TimeLogSummary[];
  draftMinutes: number;
  submittedMinutes: number;
  approvedMinutes: number;
}

export interface AssignmentSummary {
  employeeId: number;
  employeeName: string;
  role: string | null;
  status: AssignmentStatus;
  assignedDate: string | null;
  acceptedAt: string | null;
  startedAt: string | null;
  completedAt: string | null;
}

export interface ChecklistItem {
  id: number;
  content: string;
  isCompleted: boolean;
  orderIndex: number;
}

export interface Checklist {
  id: number;
  name: string;
  items: ChecklistItem[];
}

export interface CommentSummary {
  id: number;
  content: string;
  audioUrl?: string | null;
  imageUrl?: string | null;
  workLineId?: number | null;
  tagLabel?: string | null;
  authorId?: number | null;
  authorName: string | null;
  role: string | null;
  createdAt: string;
  /** @mentioned user ids, comma-separated. */
  mentionedUserIds?: string | null;
}

export interface AttachmentSummary {
  id: number;
  fileName: string;
  fileUrl: string;
}

export interface ProgressMediaItem {
  mediaType: MediaType;
  fileUrl: string;
  caption?: string;
  latitude?: number;
  longitude?: number;
}

export interface ProgressSummary {
  id: number;
  employeeName: string | null;
  progressPercent: number | null;
  remarks: string | null;
  timeSpentMinutes: number | null;
  createdAt: string;
  media: ProgressMediaItem[];
}

export interface IssueSummary {
  id: number;
  issueType: IssueType;
  description: string | null;
  status: 'OPEN' | 'ACKNOWLEDGED' | 'RESOLVED';
  employeeName: string | null;
  reportedAt: string;
  resolvedAt: string | null;
}

export interface MaterialUsageSummary {
  id: number;
  productName: string | null;
  quantityUsed: number;
  unit: string | null;
  usedByName: string | null;
  usedAt: string;
  remarks: string | null;
}

export interface CheckInSummary {
  id: number;
  employeeName: string | null;
  checkInTime: string | null;
  checkOutTime: string | null;
  checkInLatitude: number | null;
  checkInLongitude: number | null;
  locationLabel: string | null;
}

export type LeadFormType =
  | 'FOLLOW_UP' | 'REQUIREMENT' | 'QUALIFY' | 'SCHEDULE_VISIT' | 'SITE_VISIT' | 'REVIEW';

export interface LeadFormMedia { url: string; type: string; caption?: string }

export interface LeadFormPayload {
  outcome?: string;
  notes?: string;
  nextFollowUpDate?: string;
  media?: LeadFormMedia[];
  data?: Record<string, string | number | boolean | null>;
}

/** Read-only snapshot of the original lead (as captured), shown on lead-workflow tasks so the field
 *  employee has full context. Mirrors EmployeeTaskService.toLeadInfo — all fields optional/nullable. */
export interface LeadInfo {
  id?: number;
  leadNumber?: string | null;
  /** 0-100 — how much of the requirement is collected (ten checks × 10%). */
  requirementPercent?: number | null;
  name?: string | null;
  companyName?: string | null;
  contactPerson?: string | null;
  leadType?: string | null;
  leadSource?: string | null;
  priority?: string | null;
  status?: string | null;
  stage?: string | null;
  leadTemperature?: string | null;
  rating?: number | null;
  mobileNumber?: string | null;
  alternateMobile?: string | null;
  whatsappNumber?: string | null;
  email?: string | null;
  gstNumber?: string | null;
  address?: string | null;
  city?: string | null;
  district?: string | null;
  state?: string | null;
  pincode?: string | null;
  landmark?: string | null;
  googleMapLocation?: string | null;
  propertyType?: string | null;
  propertyName?: string | null;
  siteAddress?: string | null;
  currentConstructionStage?: string | null;
  floorCount?: number | null;
  areaSqft?: number | string | null;
  expectedWorkArea?: number | string | null;
  requirementCategory?: string | null;
  requirementProduct?: string | null;
  projectDescription?: string | null;
  customerRequirements?: string | null;
  roomsRequired?: string | null;
  specialRequests?: string | null;
  preferredDesignStyle?: string | null;
  preferredMaterial?: string | null;
  preferredColorTheme?: string | null;
  estimatedDuration?: string | null;
  preferredCompletionDate?: string | null;
  scope?: string[];
  estimatedBudget?: number | string | null;
  minimumBudget?: number | string | null;
  maximumBudget?: number | string | null;
  expectedProjectValue?: number | string | null;
  paymentPreference?: string | null;
  expectedStartDate?: string | null;
  expectedEndDate?: string | null;
  nextFollowUpDate?: string | null;
  nextFollowUpTime?: string | null;
  followUpNotes?: string | null;
  siteVisitDate?: string | null;
  referralType?: string | null;
  referrerName?: string | null;
  referrerContact?: string | null;
  referralNotes?: string | null;
  remarks?: string | null;
  /** Who brought the lead in / handles it. */
  leadOwnerName?: string | null;
  salesExecutiveName?: string | null;
  referredByEmployeeName?: string | null;
  capturedByName?: string | null;
  capturedAt?: string | null;
  media?: LeadMediaItem[];
}

/** The customer behind any task (project, field work, service, walk-in install) and how to reach them. */
export interface TaskContact {
  customerId?: number | null;
  name?: string | null;
  phone?: string | null;
  alternatePhone?: string | null;
  whatsappNumber?: string | null;
  email?: string | null;
  address?: string | null;
  city?: string | null;
  pincode?: string | null;
  mapUrl?: string | null;
  /** The project's sales executive — who got the job. */
  salesExecutiveName?: string | null;
  projectManagerName?: string | null;
}

/** A photo / voice note / video / file attached to the lead at capture. */
export interface LeadMediaItem {
  fileName?: string | null;
  fileUrl: string;
  category?: string | null;
  kind: 'IMAGE' | 'AUDIO' | 'VIDEO' | 'FILE';
}

/** Rich read-only context shown on the shared "Execution & Installation" task. */
export interface ProjectExecutionInfo {
  projectCode?: string | null;
  projectName?: string | null;
  hasQuotation?: boolean;
  status?: string | null;
  progress?: number | null;
  startDate?: string | null;
  endDate?: string | null;
  customer?: { name?: string | null; phone?: string | null; email?: string | null; city?: string | null } | null;
  rooms?: Array<{
    room?: string | null; floor?: string | null; roomType?: string | null;
    items?: Array<{
      name?: string | null; description?: string | null; quantity?: number | string | null; unit?: string | null;
      status?: string | null; progress?: number | null;
      /** Quoted line photo, else the catalogue product photo. */
      imageUrl?: string | null;
    }>;
  }>;
  materials?: Array<{ product?: string | null; quantity?: number | string | null; unit?: string | null }>;
  measurements?: Array<{
    room?: string | null; roomType?: string | null; floor?: string | null;
    length?: number | null; width?: number | null; height?: number | null; floorArea?: number | null;
  }>;
  payments?: Array<{
    id?: number | null;
    amount?: number | string | null; status?: string | null; date?: string | null;
    recordedAt?: string | null;
    method?: string | null; collectedBy?: string | null;
    /** UPI / transaction reference. */
    reference?: string | null;
    /** The employee's note when they recorded it. */
    note?: string | null;
    receiptUrl?: string | null;
  }>;
  collectedPending?: number | string | null;
  collectedConfirmed?: number | string | null;
  /** Order value: the approved quote's total, else the project budget. */
  contractValue?: number | string | null;
  /** Order value minus confirmed payments. */
  balanceDue?: number | string | null;
  /** Order value minus confirmed AND awaiting-check payments — what is still to ask the customer for. */
  pendingToCollect?: number | string | null;
}

export interface InstallOrderInfo {
  orders: { id: number; code: string; status: string; itemCount: number }[];
  items?: { id: number; orderCode: string; description: string; quantity: number; unit?: string | null; ready: boolean; delivered: boolean }[];
  otherPendingOnBill?: number;
  /** Every order is Completed — the installer can take it out. */
  ready: boolean;
  installed: boolean;
  invoiceNumber?: string | null;
  /** Still owed on the bill — the installer collects it on site. */
  balanceDue: number;
  customerName?: string | null;
  customerPhone?: string | null;
  customerAddress?: string | null;
  mapLink?: string | null;
}

export interface TaskDetail extends Omit<TaskCard, 'closedByOffice'> {
  /** Owner / PM / admin of the task: may add helpers. */
  canManageTeam?: boolean;
  cancelRequest?: { id: number; reasonCode: string; reason: string; targetType: string; requesterName: string } | null;
  closedByOffice?: { by: string | null; at: string | null; note: string | null } | null;
  description: string | null;
  assignmentType: 'SINGLE_EMPLOYEE' | 'MULTIPLE_EMPLOYEES' | 'TEAM' | null;
  completionRule: string | null;
  formType?: LeadFormType | null;
  leadId?: number | null;
  lead?: LeadInfo | null;
  projectExecution?: boolean;
  /** An older project's separate "Installation" task (newer projects carry it inside Execution). */
  projectInstallation?: boolean;
  /** Project tracked by Category → Product work lines (see /api/project-work). */
  workTracking?: boolean;
  projectId?: number | null;
  /** Admin approval of this task closes the project (Installation, or Execution on older projects). */
  closingTask?: boolean;
  /** A counter-sale installation task that installs stitched orders — closes through Mark Installed. */
  installOrder?: InstallOrderInfo | null;
  /** A stitching / making task's order (items, specs, steps, history). */
  order?: OrderView | null;
  /** The signed-in user's id — tells "my" chat messages apart. */
  viewerId?: number | null;
  projectInfo?: ProjectExecutionInfo | null;
  moduleDriven?: boolean;
  moduleLink?: string | null;
  moduleLabel?: string | null;
  customer: string | null;
  location: string | null;
  mapUrl?: string | null;
  contact?: TaskContact | null;
  estimatedHours: number | null;
  actualHours: number | null;
  startDate: string | null;
  completedDate: string | null;
  team: AssignmentSummary[];
  checklist: Checklist[];
  comments: CommentSummary[];
  /** Who can be @mentioned in this task's team chat. */
  mentionable?: { userId: number; name: string }[];
  attachments: AttachmentSummary[];
  progress: ProgressSummary[];
  issues: IssueSummary[];
  materialUsage: MaterialUsageSummary[];
  checkins: CheckInSummary[];
}

export interface HomeSummary {
  dueToday: number;
  overdue: number;
  upcoming: number;
  completedToday: number;
  todaysTasks: TaskCard[];
  availableCount?: number;
}

export interface ReportsSummary {
  totalTasks: number;
  completedTasks: number;
  delayedTasks: number;
  reworkTasks: number;
  averageActualHours: number;
  completedByEmployee: Record<string, number>;
}

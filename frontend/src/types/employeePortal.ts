// Types for the Employee Self-Service Portal (/api/employee-portal).
// The backend returns JPA entities for profile/attendance/leave/salary/documents and
// hand-built Maps for the dashboard + projects, so entity types are precise and the
// Map-backed ones are intentionally loose.

export interface EmployeeProfile {
  id: number;
  employeeCode: string;
  firstName: string;
  lastName: string;
  email: string;
  phone: string | null;
  designation: string | null;
  status: string;
  dateOfJoining: string | null;
  profilePhotoUrl: string | null;
  emergencyContactName: string | null;
  emergencyContactPhone: string | null;
  salaryType: string | null;
  shift: string | null;
  baseSalary: number | null;
  pfNumber: string | null;
  esiNumber: string | null;
  bankAccount: string | null;
  ifsc: string | null;
  uan: string | null;
  department?: { id: number; name: string } | null;
  workforce?: Record<string, unknown> | null;
}

export interface TimeSession {
  checkInTime: string | null;
  checkOutTime: string | null;
  breakMinutes: number;
  onBreak: boolean;
  running: boolean;
  verificationMethod?: string | null; // GEO | BIOMETRIC | DEVICE | NONE
  verified?: boolean;
  flagged?: boolean;
  flagReason?: string | null;
  approvalStatus?: string | null; // PENDING | APPROVED | REJECTED
  payable?: boolean;               // counts toward pay (verified, or approved)
  approvalNote?: string | null;    // admin's reason when rejecting
  checkInSource?: string | null;   // PHONE | MANUAL
  checkOutSource?: string | null;
  fieldNote?: string | null;
}

export interface AttendanceCorrection {
  id: number;
  date: string;
  type: string; // FIX_IN | FIX_OUT | ADD_DAY
  requestedCheckIn: string | null;
  requestedCheckOut: string | null;
  originalCheckIn: string | null;
  originalCheckOut: string | null;
  reason: string | null;
  status: string; // PENDING | APPROVED | REJECTED
  reviewRemarks: string | null;
}

export interface TimeStatus {
  clockedIn: boolean;
  onBreak: boolean;
  checkInTime: string | null;
  checkOutTime: string | null;
  breakMinutes: number;
  sessionsToday: number;
  hourlyRate: number | null;
  todayHours: number;
  todayOvertime: number;
  todayEarnings: number;
  weekEarnings: number;
  monthEarnings: number;
  standardDailyHours: number;
  overtimeRate?: number | null;
  maxDailyHours?: number | null;
  dailyTargetEarnings: number | null;
  sessions: TimeSession[];
  attendanceMethod?: string; // GEO | OFFICE_DEVICE | ANY
  todayPendingHours?: number; // waiting for admin approval — not in todayHours yet
  attendanceMethodRequested?: string | null; // pending admin-approved switch
  biometricRegistered?: boolean;
}

export interface EmployeeDashboard {
  employee: EmployeeProfile;
  todayAttendance: string; // NOT_MARKED | PRESENT | ABSENT | HALF_DAY | LEAVE
  todayCheckIn: string | null;
  todayCheckOut: string | null;
  todaysTasks: number;
  overdueTasks: number;
  upcomingDeadlines: number;
  assignedProjects: number;
  pendingLeaves: number;
  leaveBalance: number;
  lastSalaryStatus: string; // NONE | PENDING | PAID
  lastSalaryMonth: string | null;
  unreadNotifications: number;
  profileCompletion: number;
  time: TimeStatus;
  performance?: DashboardPerformance;
  requests?: DashboardRequests;
  recentActivity?: Record<string, RecentActivityItem | null>;
}

export interface DashboardPerformance {
  tasksCompletedThisWeek: number;
  tasksCompletedToday: number;
  tasksPending: number;
  hoursToday: number | null;
  hoursThisWeek: number | null;
  overtimeHours: number | null;
  monthEarnings: number | null;
  attendancePercentage: number;
  productivityScore: number;
}

export interface DashboardRequests {
  materialRequests: number;
  manpowerRequests: number;
  leaveRequests: number;
  leads: number;
  dailyReports: number;
  pendingApprovals: number;
}

export interface RecentActivityItem {
  label: string;
  status: string;
}

export interface TimesheetLine {
  date: string;
  status: string;
  checkIn: string | null;
  checkOut: string | null;
  breakMinutes: number;
  hours: number;
  overtime: number;
  regularEarnings: number;
  overtimeEarnings: number;
  earnings: number;
  weekend: boolean;
  sessions: number;
  pendingHours: number;
}

export type TimesheetPeriod = 'DAILY' | 'WEEKLY' | 'MONTHLY' | 'LAST_MONTH' | 'CUSTOM';

export interface Timesheet {
  period: TimesheetPeriod;
  from: string;
  to: string;
  hourlyRate: number | null;
  overtimeRate: number | null;
  weekendRate: number | null;
  standardDailyHours: number;
  lines: TimesheetLine[];
  daysWorked: number;
  totalHours: number;
  regularHours: number;
  totalOvertime: number;
  weekendHours: number;
  regularEarnings: number;
  overtimeEarnings: number;
  weekendEarnings: number;
  totalEarnings: number;
  avgDailyEarnings: number;
  avgDailyHours: number;
  /** Flagged punches awaiting admin approval — not included in the totals. */
  pendingHours: number;
  pendingEarningsEstimate: number;
}

export interface AttendanceEntry {
  id: number;
  date: string;
  status: string; // PRESENT | ABSENT | HALF_DAY | LEAVE
  checkInTime: string | null;
  checkOutTime: string | null;
  remarks: string | null;
}

export type LeaveStatus = 'PENDING' | 'APPROVED' | 'REJECTED';

export interface LeaveRequestEntry {
  id: number;
  startDate: string;
  endDate: string;
  type: string; // SICK | CASUAL | EARNED | MATERNITY
  reason: string | null;
  status: LeaveStatus;
  approvedBy: string | null;
}

export interface LeaveBalance {
  annualAllowance: number;
  taken: number;
  remaining: number;
}

export interface Payslip {
  id: number;
  month: number;
  year: number;
  basic: number;
  hra: number;
  overtimeAmount: number;
  bonus: number;
  incentive: number;
  grossEarnings: number;
  pfAmount: number;
  esiAmount: number;
  professionalTax: number;
  advanceRecovery: number;
  loanRecovery: number;
  leaveDeduction: number;
  totalDeductions: number;
  netSalary: number;
  status: string; // PENDING | PAID
  paymentDate: string | null;
  payslipNumber: string | null;
  workingDays: number | null;
  paidDays: number | null;
  lopDays: number | null;
  // Hourly payslip breakdown (V25)
  payType?: string;
  hourlyRate?: number | null;
  overtimeRate?: number | null;
  workedHours?: number | null;
  regularHours?: number | null;
  overtimeHours?: number | null;
  attendanceDays?: number | null;
  regularEarnings?: number | null;
  projectBonus?: number | null;
  manualBonus?: number | null;
  manualDeduction?: number | null;
  monthlySalary?: number | null;
  standardHours?: number | null;
  lineItems?: { id: number; category: string; label: string; amount: number }[] | null;
  allowances?: number | null;
  otherEarnings?: number | null;
  otherDeductions?: number | null;
  remarks?: string | null;
  /** Money already handed over before this payslip (travel/food paid in cash, etc.). */
  alreadyPaid?: number | null;
}

export interface SalarySummary {
  structure?: Record<string, unknown> | null;
  baseSalary: number | null;
  salaryType: string | null;
  payslips: Payslip[];
}

export interface EmployeeDocumentEntry {
  id: number;
  documentName: string;
  documentType: string;
  fileUrl: string;
  uploadedDate: string | null;
}

/** An employee self-edit awaiting (or resolved by) admin approval. */
export interface ProfileChangeRequest {
  id: number;
  changeType: 'PROFILE' | 'DOCUMENT';
  status: 'PENDING' | 'APPROVED' | 'REJECTED';
  proposedPhone: string | null;
  proposedEmergencyName: string | null;
  proposedEmergencyPhone: string | null;
  proposedPhotoUrl: string | null;
  proposedFirstName: string | null;
  proposedLastName: string | null;
  proposedBankAccount: string | null;
  proposedIfsc: string | null;
  proposedPfNumber: string | null;
  proposedEsiNumber: string | null;
  proposedUan: string | null;
  docName: string | null;
  docType: string | null;
  docFileUrl: string | null;
  reviewRemarks: string | null;
  reviewedAt: string | null;
  createdAt: string | null;
}

export interface ProfileChangeBody {
  phone?: string;
  emergencyContactName?: string;
  emergencyContactPhone?: string;
  profilePhotoUrl?: string;
  firstName?: string;
  lastName?: string;
  bankAccount?: string;
  ifsc?: string;
  pfNumber?: string;
  esiNumber?: string;
  uan?: string;
}

export interface DocumentSubmitBody {
  documentName: string;
  documentType: string;
  fileUrl: string;
}

export interface MyProject {
  id: number;
  projectName: string;
  location: string | null;
  status: string;
  progress: number | null;
  projectManager: string | null;
  myTaskCount: number;
  myCompletedCount: number;
}

export interface OtherProject {
  id: number;
  projectName: string;
  location: string | null;
  status: string;
  progress: number | null;
  projectManager: string | null;
  openTaskCount: number;
}

/** A task an employee can pick up (self-assign). Shape mirrors the task card used elsewhere. */
export interface PickableTask {
  id: number;
  taskName: string;
  status: string;
  priority: string | null;
  dueDate: string | null;
  room: string | null;
  floor: string | null;
  itemName: string | null;
}

// --- Operational self-service (Phase 2) ---------------------------------

export interface MaterialOption {
  id: number;
  name: string;
  unit: string | null;
}

export interface MaterialRequestItem {
  id: number;
  product?: { id: number; name: string; unit?: string | null } | null;
  quantity: number;
  issuedQuantity?: number;
}

export interface MaterialRequestEntry {
  id: number;
  requestNumber: string;
  status: string; // PENDING | APPROVED | REJECTED | ISSUED
  remarks: string | null;
  project?: { id: number; projectName?: string } | null;
  items: MaterialRequestItem[];
  createdAt?: string;
}

export interface MaterialRequestCreateBody {
  projectId?: number | null;
  taskId?: number | null;
  reason?: string;
  priority?: string;
  expectedDate?: string;
  items: { productId: number; quantity: number }[];
}

export interface LeadSummary {
  id: number;
  leadNumber: string;
  name: string;
  mobileNumber: string | null;
  alternateMobile?: string | null;
  ownerName?: string | null;
  siteAddress?: string | null;
  googleMapLocation?: string | null;
  email: string | null;
  city: string | null;
  status: string;
  stage: string | null;
  requirementCategory: string | null;
  requirementProduct: string | null;
  enquiryType?: string | null;
  requirementService?: string | null;
  requirementOther?: string | null;
  estimatedBudget: number | null;
  siteVisitDate: string | null;
  createdAt: string | null;
  isConverted?: boolean;
  rating?: number | null;
  leadTemperature?: string | null;
  nextFollowUpDate?: string | null;
  nextFollowUpTime?: string | null;
  address?: string | null;
  requirement?: string | null;
  notes?: string | null;
}

export interface LeadPage {
  items: LeadSummary[];
  total: number;
  hasMore: boolean;
}

export interface LeadCreateBody {
  name: string;
  mobileNumber?: string;
  email?: string;
  address?: string;
  city?: string;
  requirementCategory?: string;
  requirementProduct?: string;
  enquiryType?: string; // PRODUCT | SERVICE | OTHER
  requirementService?: string; // website service titles, comma-separated
  requirementOther?: string;
  requirement?: string;
  estimatedBudget?: number | string;
  rating?: number;
  preferredVisitDate?: string;
  notes?: string;
  /** Photos + voice notes captured at creation, persisted server-side as LeadDocuments. */
  documents?: { fileName: string; fileUrl: string; documentType: string; category: string }[];
}

// --- Phase 3 net-new modules --------------------------------------------

export interface ManpowerRequestEntry {
  id: number;
  requestNumber: string;
  status: string; // PENDING | APPROVED | REJECTED | ASSIGNED
  project?: { id: number; projectName?: string } | null;
  currentWorkers: number | null;
  requiredWorkers: number;
  skillRequired: string | null;
  reason: string | null;
  priority: string | null;
  requiredDate: string | null;
  remarks: string | null;
  createdAt?: string;
}

export interface ManpowerRequestCreateBody {
  projectId?: number | null;
  taskId?: number | null;
  currentWorkers?: number | string;
  requiredWorkers: number | string;
  skillRequired?: string;
  reason?: string;
  priority?: string;
  requiredDate?: string;
}

export interface DailyReportMediaItem {
  id?: number;
  mediaType: string; // PHOTO | VIDEO
  fileUrl: string;
  caption?: string | null;
}

export interface DailyReportEntry {
  id: number;
  reportDate: string;
  status: string;
  project?: { id: number; projectName?: string } | null;
  todaysWork: string | null;
  hoursWorked: number | null;
  completedWork: string | null;
  pendingWork: string | null;
  problems: string | null;
  materialUsed: string | null;
  materialRequired: string | null;
  remarks: string | null;
  managerComment: string | null;
  cashCollected?: number | null;
  cashPaymentMethod?: string | null;
  media: DailyReportMediaItem[];
  createdAt?: string;
}

export interface DailyReportCreateBody {
  projectId?: number | null;
  leadId?: number | null;
  taskId?: number | null;
  reportDate?: string;
  todaysWork?: string;
  hoursWorked?: number | string;
  completedWork?: string;
  pendingWork?: string;
  problems?: string;
  materialUsed?: string;
  materialRequired?: string;
  remarks?: string;
  cashCollected?: number | string;
  cashPaymentMethod?: string;
  cashReference?: string;
  media?: { mediaType: string; fileUrl: string; caption?: string }[];
}

export interface PersonalReminderEntry {
  id: number;
  title: string;
  notes: string | null;
  dueDate: string | null;
  priority: string | null;
  status: string; // PENDING | DONE
  completedAt: string | null;
}

export interface ReminderCreateBody {
  title: string;
  notes?: string;
  dueDate?: string;
  priority?: string;
}

export interface BonusEntry {
  id: number;
  bonusType: string; // PROJECT_COMPLETION | PERFORMANCE | FESTIVAL | ATTENDANCE | OTHER
  amount: number;
  status: string; // PENDING | APPROVED | PAID
  reason: string | null;
  awardDate: string | null;
  projectName: string | null;
}

export interface RewardRow {
  rate?: number; paidCount: number; pendingCount: number; paidAmount: number; pendingAmount: number;
  convertedCount?: number; verifiedCount?: number;
}
export interface MyRewards {
  leads: RewardRow; projects: RewardRow; reviews: RewardRow;
  paidTotal: number; pendingTotal: number; earnedTotal: number;
  /** This month's attendance against the work-incentive bar (X days of Y hrs, or total hrs ÷ X ≥ Y). */
  eligibility?: {
    enabled: boolean; met: boolean; daysNeeded: number; hoursPerDay: number;
    qualifyingDays: number; totalHours: number; totalHoursNeeded: number;
  };
}

export interface RewardHistoryItem {
  id: number;
  code: string | null;
  name: string | null;
  month: string | null; // yyyy-MM the incentive was earned
  amount: number;
  status: 'PAID' | 'PENDING' | 'IN_PROGRESS';
  tasks: { id: number; name: string; date: string | null }[];
}
export interface RewardHistory {
  items: RewardHistoryItem[];
}

export interface MyBonuses {
  bonuses: BonusEntry[];
  bonusPaidTotal: number;
  bonusPendingTotal: number;
}

/**
 * One month's read-only earnings preview (see EmployeePortalService.getMonthlyEarnings). `amount` is
 * the pay earned for work (hourly attendance earnings, or the salaried gross); `incentive` and
 * `bonus` are that month's bonuses. `official` is set when a payslip has already been generated for
 * the month; otherwise `preview` is true. `current` flags the running (partial) month.
 */
export interface MonthlyEarning {
  month: number;
  year: number;
  payType: 'HOURLY' | 'MONTHLY';
  amount: number;
  incentive: number;
  bonus: number;
  total: number;
  workedHours?: number;
  overtimeHours?: number;
  attendanceDays?: number;
  official: { id: number; status: string; netSalary: number } | null;
  preview: boolean;
  current: boolean;
  /** total is the payslip engine's dry-run net (after deductions), not the rough estimate */
  exact?: boolean;
}

/** One of the employee's loans (for display; the repayment picker filters to outstanding ones). */
export interface MyLoan {
  id: number;
  principal: number;
  emiAmount: number;
  recoveredAmount?: number;
  balance: number;
  status?: string; // ACTIVE | CLOSED
  disbursedDate?: string;
}

/** One of the employee's salary advances (for display). */
export interface MyAdvance {
  id: number;
  amount: number;
  monthlyRecovery?: number;
  recoveredAmount?: number;
  balance: number;
  status?: string; // PENDING | APPROVED | RECOVERING | RECOVERED
  reason?: string;
  advanceDate?: string;
}

/** One "gift": money was given to the employee (bonus, incentive, allowance or salary). */
export interface Celebration {
  id: number;
  kind: 'BONUS' | 'INCENTIVE' | 'ALLOWANCE' | 'SALARY';
  title: string;
  note?: string | null;
  amount: number;
  rewardDate: string;
  opened: boolean;
}
export interface MyCelebrations { items: Celebration[]; unopened: number; monthTotal: number }

export type PayrollRequestType = 'ADVANCE' | 'REPAY' | 'LOAN_REPAYMENT' | 'ADVANCE_REPAYMENT' | 'SET_RECOVERY' | 'OTHER' | 'ALLOWANCE';

/** One of the employee's money requests. */
export interface PayrollRequestEntry {
  id: number;
  requestType: PayrollRequestType;
  direction: 'DEBIT' | 'CREDIT';
  amount: number;
  monthlyRecovery?: number | null;
  targetMonth?: number | null;
  targetYear?: number | null;
  loanId?: number | null;
  advanceId?: number | null;
  allowanceType?: 'TRAVEL' | 'FOOD' | null;
  requestDate?: string | null;
  alreadyPaid?: boolean;
  paidOn?: string | null;
  paidMode?: string | null;
  appliedSalaryRecordId?: number | null;
  reason?: string;
  status: string; // PENDING | APPROVED | APPLIED | CONVERTED | REJECTED
  adminRemarks?: string;
  createdAt?: string;
}

export interface PayrollRequestCreateBody {
  requestType: PayrollRequestType;
  amount: number;
  reason?: string;
  direction?: 'DEBIT' | 'CREDIT';
  monthlyRecovery?: number;
  targetMonth?: number;
  targetYear?: number;
  loanId?: number;
  advanceId?: number;
  allowanceType?: 'TRAVEL' | 'FOOD';
  requestDate?: string;
}

// --- Goods receipt (portal) ---
export interface IncomingReceiptLine {
  productId: number;
  productName: string;
  unit?: string | null;
  ordered: number;
  received: number;
  outstanding: number;
}

export interface IncomingReceiptPo {
  purchaseOrderId: number;
  poNumber: string;
  supplierName?: string | null;
  status: string;
  expectedDeliveryDate?: string | null;
  warehouseId?: number | null;
  warehouseName?: string | null;
  items: IncomingReceiptLine[];
}

export interface ReceiptWarehouse { id: number; name: string }

export interface GoodsReceiptSubmission {
  purchaseOrderId: number;
  warehouseId?: number | null;
  supplierInvoiceNumber?: string | null;
  vehicleNumber?: string | null;
  qcStatus?: string;
  qcRemarks?: string | null;
  notes?: string | null;
  photoUrls?: string[];
  items: { productId: number; receivedQuantity: number; damagedQuantity?: number; remarks?: string | null }[];
}

export interface MyReceipt {
  id: number;
  grnNumber: string;
  status: string;
  qcStatus?: string;
  date?: string;
  warehouse?: { name?: string } | null;
  purchaseOrder?: { id?: number; poNumber?: string } | null;
}

/** Universal portal search (GET /employee-portal/search?q=). */
export interface PortalSearchTask {
  id: number; taskName: string; status: string; dueDate?: string | null; progress?: number | null; projectName?: string | null;
}
export interface PortalSearchResult {
  query: string;
  customers: {
    id: number; name: string; phone?: string | null; code?: string | null; company?: string | null; address?: string | null;
    pendingAmount: number;
    invoices: { id: number; number: string; status: string; dueDate?: string | null; total: number; balance: number }[];
    projects: { id: number; code?: string | null; name: string; status?: string | null }[];
    tasks: PortalSearchTask[];
  }[];
  leads: {
    id: number; code?: string | null; name: string; phone?: string | null; status?: string | null; stage?: string | null;
    rating?: number | null; address?: string | null; tasks: PortalSearchTask[];
  }[];
  projects: {
    id: number; code?: string | null; name: string; status?: string | null; address?: string | null; dueDate?: string | null;
    customerName?: string | null; customerPhone?: string | null; pendingAmount: number; progress: number; tasks: PortalSearchTask[];
  }[];
  parcels: {
    kind: 'SHIPMENT' | 'ORDER'; id: number; code: string; status: string;
    transporter?: string | null; place?: string | null; dispatchDate?: string | null; receivedAt?: string | null; poNumber?: string | null;
    workType?: string | null; bundleNo?: number | null; bundleTotal?: number | null; dueDate?: string | null; deliveredAt?: string | null;
    customerName?: string | null; customerPhone?: string | null; taskId?: number | null; balanceDue?: number | null;
  }[];
}

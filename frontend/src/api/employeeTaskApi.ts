import api from '../lib/api';
import {
  TaskCard, TaskDetail, HomeSummary, ReportsSummary, ProgressMediaItem,
  Timesheet, TimeLogSummary, LeadFormPayload,
} from '../types/employeeTask';

// Thin typed wrapper around /api/employee-tasks (mobile field-execution) endpoints,
// mirroring boqApi.ts's conventions.

const BASE = '/employee-tasks';

export interface LeadPhoto {
  id: number;
  fileUrl: string;
  fileName?: string;
  category?: string;
  uploadedByName?: string;
  createdAt?: string;
  /** Added by the signed-in employee — only these can be removed from the task page. */
  mine: boolean;
}

export const employeeTaskApi = {
  home: () => api.get<HomeSummary>(`${BASE}/home`).then((r) => r.data),
  myTasks: (params?: { status?: string; search?: string }) => {
    const query = new URLSearchParams();
    if (params?.status) query.set('status', params.status);
    if (params?.search) query.set('search', params.search);
    const qs = query.toString();
    return api.get<TaskCard[]>(`${BASE}/my-tasks${qs ? `?${qs}` : ''}`).then((r) => r.data);
  },
  detail: (id: number) => api.get<TaskDetail>(`${BASE}/${id}`).then((r) => r.data),

  // ---- Task Pool (Increment 2/6): capacity, self-pick, join ----
  pool: () => api.get<TaskCard[]>(`${BASE}/pool`).then((r) => r.data),
  pick: (id: number) => api.post(`${BASE}/${id}/pick`).then((r) => r.data),
  join: (id: number) => api.post(`${BASE}/${id}/join`).then((r) => r.data),
  // Extend the data-entry hold window when still working, so the task isn't auto-released.
  extendHold: (id: number) => api.post<TaskCard>(`${BASE}/${id}/extend-hold`).then((r) => r.data),

  // ---- Task time tracking → payroll approval (Increment 5/6) ----
  timeStart: (id: number) => api.post<TimeLogSummary>(`${BASE}/${id}/time/start`).then((r) => r.data),
  timePause: (id: number) => api.post<TimeLogSummary>(`${BASE}/${id}/time/pause`).then((r) => r.data),
  timeResume: (id: number) => api.post<TimeLogSummary>(`${BASE}/${id}/time/resume`).then((r) => r.data),
  timeStop: (id: number) => api.post<TimeLogSummary>(`${BASE}/${id}/time/stop`).then((r) => r.data),
  timesheet: (from: string, to: string) =>
    api.get<Timesheet>(`${BASE}/time/timesheet?from=${from}&to=${to}`).then((r) => r.data),
  submitTime: (from: string, to: string) =>
    api.post<{ submitted: number }>(`${BASE}/time/submit?from=${from}&to=${to}`).then((r) => r.data),
  pendingTime: () => api.get<TimeLogSummary[]>(`${BASE}/time/pending`).then((r) => r.data),
  approveTime: (logId: number) => api.post(`${BASE}/time/${logId}/approve`).then((r) => r.data),
  rejectTime: (logId: number, remarks?: string) =>
    api.post(`${BASE}/time/${logId}/reject`, { remarks }).then((r) => r.data),
  approvedHours: (employeeId: number, from: string, to: string) =>
    api.get(`${BASE}/time/approved-hours?employeeId=${employeeId}&from=${from}&to=${to}`).then((r) => r.data),

  assign: (id: number, employeeIds: number[], role?: string) =>
    api.post(`${BASE}/${id}/assignments`, { employeeIds, role }).then((r) => r.data),
  // Unified: assign any workforce resource(s) — employees and/or contractors.
  assignResources: (
    id: number,
    resources: { resourceType: string; resourceId: number; role?: string }[],
  ) => api.post(`${BASE}/${id}/assignments`, { resources }).then((r) => r.data),
  unassign: (id: number, employeeId: number) => api.delete(`${BASE}/${id}/assignments/${employeeId}`),
  unassignResource: (id: number, resourceType: string, resourceId: number) =>
    api.delete(`${BASE}/${id}/assignments/${resourceType}/${resourceId}`),

  accept: (id: number) => api.post(`${BASE}/${id}/accept`).then((r) => r.data),
  start: (id: number) => api.post(`${BASE}/${id}/start`).then((r) => r.data),
  pause: (id: number, remarks?: string) => api.post(`${BASE}/${id}/pause`, { remarks }).then((r) => r.data),
  resume: (id: number) => api.post(`${BASE}/${id}/resume`).then((r) => r.data),
  complete: (id: number, remarks?: string, force?: boolean) => api.post(`${BASE}/${id}/complete`, { remarks, force }).then((r) => r.data),
  // Lead Works: details still missing (site location, photos, visit notes, quote) — warnings, not blockers.
  completionCheck: (id: number): Promise<{ missing: string[] }> =>
    api.get(`${BASE}/${id}/completion-check`).then((r) => r.data?.data ?? r.data),
  // Record how much the customer paid on a project execution task → PENDING_APPROVAL payment (admin verifies).
  collectPayment: (id: number, payload: { amount: number | string; method?: string; note?: string; reference?: string; receiptUrl?: string }) =>
    api.post(`${BASE}/${id}/collect-payment`, payload).then((r) => r.data),
  // Installer on site: collect the balance, mark the bill's stitched orders installed (closes the task).
  markInstalled: (id: number, payload: { itemIds?: number[]; payments?: { method: string; amount: number }[]; deliveredTo?: string; note?: string; photoUrl?: string }) =>
    api.post(`${BASE}/${id}/mark-installed`, payload).then((r) => r.data),
  // Lead-workflow structured form: captures data, writes it onto the lead, then completes the task.
  submitLeadForm: (id: number, payload: LeadFormPayload) =>
    api.post(`${BASE}/${id}/lead-form`, payload).then((r) => r.data),
  // Latest captured draft for a lead task — prefill on a re-collected follow-up.
  leadFormDraft: (id: number) =>
    api.get<Record<string, any>>(`${BASE}/${id}/lead-form/draft`).then((r) => r.data),
  // Collect Requirement "Save changes": edit the lead's details without completing the task.
  saveLeadForm: (id: number, data: Record<string, string | boolean>) =>
    api.post(`${BASE}/${id}/lead-form/save`, { data }).then((r) => r.data),
  // Lead workspace: edit the requirement while any task on the lead is held (works after Collect Requirement is done).
  saveLeadDetails: (leadId: number, data: Record<string, string | boolean>) =>
    api.post(`${BASE}/lead/${leadId}/details`, { data }).then((r) => r.data),
  // Photos on the task's lead (its Documents tab) — list, add an uploaded one, remove one you added.
  leadPhotos: (id: number) => api.get<LeadPhoto[]>(`${BASE}/${id}/lead-photos`).then((r) => r.data),
  addLeadPhoto: (id: number, payload: { fileUrl: string; fileName?: string }) =>
    api.post<LeadPhoto>(`${BASE}/${id}/lead-photos`, payload).then((r) => r.data),
  deleteLeadPhoto: (id: number, documentId: number) =>
    api.delete(`${BASE}/${id}/lead-photos/${documentId}`).then((r) => r.data),

  // Lead-scoped (the in-portal module screens are opened by leadId, not task id):
  // schedule a second site visit — spawns a repeat visit task and holds the BOQ step.
  scheduleRevisit: (leadId: number, payload: { nextVisitDate?: string; notes?: string }) =>
    api.post(`${BASE}/lead/${leadId}/revisit`, payload).then((r) => r.data),
  // Approve the lead's quotation and convert it to a project (optional advance = first payment).
  convertProject: (leadId: number, payload: { advanceAmount?: string | number; advancePaymentMethod?: string }) =>
    api.post(`${BASE}/lead/${leadId}/convert-project`, payload).then((r) => r.data),
  approve: (id: number) => api.post(`${BASE}/${id}/approve`).then((r) => r.data),
  reject: (id: number, remarks: string) => api.post(`${BASE}/${id}/reject`, { remarks }).then((r) => r.data),

  addProgress: (id: number, payload: { progressPercent?: number; remarks?: string; timeSpentMinutes?: number; media?: ProgressMediaItem[] }) =>
    api.post(`${BASE}/${id}/progress`, payload).then((r) => r.data),

  toggleChecklistItem: (itemId: number) => api.post(`${BASE}/checklist-items/${itemId}/toggle`).then((r) => r.data),
  addChecklistItem: (id: number, content: string, checklistName?: string) =>
    api.post(`${BASE}/${id}/checklist`, { content, checklistName }).then((r) => r.data),

  reportIssue: (id: number, issueType: string, description: string) =>
    api.post(`${BASE}/${id}/issues`, { issueType, description }).then((r) => r.data),
  getIssues: (id: number) => api.get(`${BASE}/${id}/issues`).then((r) => r.data),

  logMaterialUsage: (id: number, productId: number, quantity: number, remarks?: string) =>
    api.post(`${BASE}/${id}/material-usage`, { productId, quantity, remarks }).then((r) => r.data),

  /** Stitching task: move its order to the next step (Order → Process → Completed). */
  advanceOrder: (id: number, payload?: { note?: string; photoUrl?: string }) =>
    api.post(`${BASE}/${id}/order/next`, payload ?? {}).then((r) => r.data),
  /** Stitching task: tick one item of its order as made. */
  setOrderItemDone: (id: number, itemId: number, done: boolean) =>
    api.post(`${BASE}/${id}/order/items/${itemId}`, { done }).then((r) => r.data),
  /** Order task: set one item's progress (0-100; 100 finishes it). */
  setOrderItemProgress: (id: number, itemId: number, progress: number) =>
    api.post(`${BASE}/${id}/order/items/${itemId}`, { progress }).then((r) => r.data),
  /** Order task: add a remark with optional photos (comma-separated URLs). */
  addOrderRemark: (id: number, payload: { note?: string; photoUrls?: string; audioUrl?: string }) =>
    api.post(`${BASE}/${id}/order/remarks`, payload).then((r) => r.data),

  /** Save the employee's current GPS position as the lead's site map pin. The optional address parts
   *  (looked up for that spot) fill only the lead's blank address fields. */
  saveSiteLocation: (id: number, payload: { latitude: number; longitude: number } & Partial<Record<'address' | 'city' | 'district' | 'state' | 'pincode', string>>) =>
    api.post(`${BASE}/${id}/site-location`, payload).then((r) => r.data),
  checkIn: (id: number, payload?: { latitude?: number; longitude?: number; locationLabel?: string }) =>
    api.post(`${BASE}/${id}/checkin`, payload).then((r) => r.data),
  checkOut: (id: number, payload?: { latitude?: number; longitude?: number }) =>
    api.post(`${BASE}/${id}/checkout`, payload).then((r) => r.data),

  reportsSummary: () => api.get<ReportsSummary>(`${BASE}/reports/summary`).then((r) => r.data),

  uploadFile: (file: File | Blob, module: string) => {
    const formData = new FormData();
    formData.append('file', file);
    formData.append('module', module);
    return api.post<{ fileUrl: string; fileName: string }>('/uploads', formData, {
      headers: { 'Content-Type': 'multipart/form-data' },
    }).then((r) => r.data);
  },
};

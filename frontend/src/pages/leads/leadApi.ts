import api from "@/lib/api";
import type { BoardColumn, DashboardMetrics, Lead, LeadCreator, LeadFilters, LeadPeriodStats, UserSummary } from "./constants";

// Thin typed wrapper around /api/leads endpoints so pages/tabs share one surface.

export interface LeadManager { managers: { userId: number; name: string }[] }

export const leadApi = {
  list(params: {
    search?: string;
    page?: number;
    size?: number;
    sortBy?: string;
    sortDir?: string;
    filters?: Partial<LeadFilters>;
  }) {
    const query = new URLSearchParams();
    if (params.search) query.set("search", params.search);
    query.set("page", String(params.page ?? 0));
    query.set("size", String(params.size ?? 10));
    if (params.sortBy) query.set("sortBy", params.sortBy);
    if (params.sortDir) query.set("sortDir", params.sortDir);
    Object.entries(params.filters || {}).forEach(([key, value]) => {
      if (value !== "" && value !== undefined && value !== null) query.set(key, String(value));
    });
    return api.get(`/leads?${query.toString()}`);
  },

  dashboard: () => api.get<DashboardMetrics>("/leads/dashboard"),
  categoryCounts: (params?: { journeyStage?: string; status?: string }) =>
    api.get<{ category: string | null; count: number }[]>("/leads/category-counts", { params }),
  // Time-boxed stats: leads entered/converted/lost + conversion rate for a period (ISO dates; omit for all-time).
  stats: (from?: string, to?: string) => {
    const q = new URLSearchParams();
    if (from) q.set("from", from);
    if (to) q.set("to", to);
    const qs = q.toString();
    return api.get<LeadPeriodStats>(`/leads/stats${qs ? `?${qs}` : ""}`);
  },
  board: (assignedEmployeeId?: string) =>
    api.get<BoardColumn[]>(`/leads/board${assignedEmployeeId ? `?assignedEmployeeId=${assignedEmployeeId}` : ""}`),
  reports: () => api.get("/leads/reports"),
  assignableUsers: () => api.get<UserSummary[]>("/leads/assignable-users"),

  get: (id: string | number) => api.get<Lead>(`/leads/${id}`),
  createdBy: (id: string | number) => api.get<LeadCreator>(`/leads/${id}/created-by`),
  /** Admin only — re-credit the lead to another employee. */
  leadManager: (id: string | number) => api.get<LeadManager>(`/leads/${id}/lead-manager`),
  setLeadManager: (id: string | number, userId: number) => api.put<LeadManager>(`/leads/${id}/lead-manager`, { userId }),
  removeLeadManager: (id: string | number, userId: number) => api.delete<LeadManager>(`/leads/${id}/lead-manager/${userId}`),
  changeCreatedBy: (id: string | number, userId: number) => api.put<LeadCreator>(`/leads/${id}/created-by`, { userId }),
  create: (payload: Partial<Lead>) => api.post<Lead>("/leads", payload),
  update: (id: number, payload: Partial<Lead>) => api.put<Lead>(`/leads/${id}`, payload),
  remove: (id: number, reason?: string) => api.delete(`/leads/${id}`, { data: { reason } }),

  updateStatus: (id: number, status: string, remarks?: string) =>
    api.put(`/leads/${id}/status?status=${encodeURIComponent(status)}${remarks ? `&remarks=${encodeURIComponent(remarks)}` : ""}`),
  /** Park under Later Follow-ups (or change the date / reason of a parked lead). */
  moveToLater: (id: number, followUpDate: string, reason: string) =>
    api.put<Lead>(`/leads/${id}/later`, { followUpDate, reason }),
  backFromLater: (id: number) => api.delete<Lead>(`/leads/${id}/later`),
  assign: (id: number, userId: number, role: string) =>
    api.post(`/leads/${id}/assignments`, { userId, role }),
  assignTeam: (id: number, roles: Record<string, number>) => api.put(`/leads/${id}/team`, roles),
  getAssignments: (id: string | number) => api.get(`/leads/${id}/assignments`),

  location: (id: string | number) => api.get<{ setBy?: string; setAt?: string }>(`/leads/${id}/location`),
  setLocation: (id: number, pin: { latitude: number; longitude: number }) =>
    api.put<{ setBy?: string; setAt?: string }>(`/leads/${id}/location`, pin),

  updateReferral: (id: number, payload: {
    referralType: string | null;
    referredByCustomerId: number | null;
    referredByEmployeeId: number | null;
    referrerName: string | null;
    referrerContact: string | null;
    referralNotes: string | null;
  }) => api.put<Lead>(`/leads/${id}/referral`, payload),

  getFollowups: (id: string | number) => api.get(`/leads/${id}/follow-ups`),
  addFollowup: (id: string | number, payload: any) => api.post(`/leads/${id}/follow-ups`, payload),

  // Structured data captured by employees completing this lead's workflow tasks (Task Data log).
  getTaskSubmissions: (id: string | number) => api.get(`/leads/${id}/task-submissions`),

  getCommunications: (id: string | number) => api.get(`/leads/${id}/communications`),
  addCommunication: (id: string | number, payload: any) => api.post(`/leads/${id}/communications`, payload),

  getNotes: (id: string | number) => api.get(`/leads/${id}/notes`),
  addNote: (id: string | number, content: string) => api.post(`/leads/${id}/notes`, { content }),
  deleteNote: (id: string | number, noteId: number) => api.delete(`/leads/${id}/notes/${noteId}`),

  getDocuments: (id: string | number) => api.get(`/leads/${id}/documents`),
  getFieldPhotos: (id: string | number) => api.get(`/leads/${id}/field-photos`),
  addDocument: (id: string | number, payload: any) => api.post(`/leads/${id}/documents`, payload),
  updateDocument: (id: string | number, documentId: number, payload: Record<string, any>) =>
    api.put(`/leads/${id}/documents/${documentId}`, payload).then((r) => r.data),
  deleteDocument: (id: string | number, documentId: number) =>
    api.delete(`/leads/${id}/documents/${documentId}`),

  getTasks: (id: string | number) => api.get(`/leads/${id}/tasks`),
  addTask: (id: string | number, payload: any) => api.post(`/leads/${id}/tasks`, payload),
  updateTaskStatus: (id: string | number, taskId: number, status: string) =>
    api.put(`/leads/${id}/tasks/${taskId}/status?status=${encodeURIComponent(status)}`),
  updateTask: (id: string | number, taskId: number, payload: any) =>
    api.put(`/leads/${id}/tasks/${taskId}`, payload),
  deleteTask: (id: string | number, taskId: number) =>
    api.delete(`/leads/${id}/tasks/${taskId}`),

  // Auto-generated workflow tasks for the lead (Requirement → Site Visit → BOQ → Quotation).
  getWorkflowTasks: (id: string | number) => api.get(`/leads/${id}/workflow-tasks`),

  getSiteVisits: (id: string | number) => api.get(`/leads/${id}/site-visits`),
  scheduleSiteVisit: (id: string | number, payload: any) => api.post(`/leads/${id}/site-visits`, payload),

  getMeasurements: (id: string | number) => api.get(`/leads/${id}/measurements`),
  getQuotations: (id: string | number) => api.get(`/leads/${id}/quotations`),
  getBoqs: (id: string | number) => api.get(`/leads/${id}/boqs`),
  getProjects: (id: string | number) => api.get(`/leads/${id}/projects`),

  getActivities: (id: string | number) => api.get(`/leads/${id}/activities`),
  getStatusHistory: (id: string | number) => api.get(`/leads/${id}/status-history`),

  convertFull: (id: string | number, payload: any) => api.post(`/leads/${id}/convert-full`, payload),
  markLost: (id: string | number, payload: {
    reason: string; competitor?: string; feedback?: string; winBackDate?: string; winBackNote?: string;
  }) => api.post(`/leads/${id}/lost`, payload),
  // Plan (or clear, with no date) when to try a lost lead again.
  scheduleWinBack: (id: string | number, payload: { date?: string; note?: string }) =>
    api.post(`/leads/${id}/win-back`, payload),
  // Bring a lost lead back into the pipeline (status defaults to the one it had before it was lost).
  reopen: (id: string | number, payload: { status?: string; remarks: string; assigneeId?: number; followUpDate?: string }) =>
    api.post(`/leads/${id}/reopen`, payload),
};

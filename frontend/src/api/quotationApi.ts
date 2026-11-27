import api from '../lib/api';
import { Quotation, PageResponse } from '../types/quotation';
import { Boq } from '../types/boq';

interface EntityRef { id: number }

const BASE = '/quotations';

export const quotationApi = {
  list(params: { search?: string; page?: number; size?: number }) {
    const query = new URLSearchParams();
    if (params.search) query.set('search', params.search);
    query.set('page', String(params.page ?? 0));
    query.set('size', String(params.size ?? 10));
    return api.get<PageResponse<Quotation>>(`${BASE}?${query.toString()}`).then((r) => r.data);
  },

  get: (id: number | string) => api.get<Quotation>(`${BASE}/${id}`).then((r) => r.data),
  create: (payload: Partial<Quotation>) => api.post<Quotation>(BASE, payload).then((r) => r.data),
  update: (id: number, payload: Partial<Quotation>) => api.put<Quotation>(`${BASE}/${id}`, payload).then((r) => r.data),
  remove: (id: number) => api.delete(`${BASE}/${id}`),

  syncFromBoq: (id: number) => api.post<Quotation>(`${BASE}/${id}/sync-from-boq`).then((r) => r.data),
  duplicate: (id: number) => api.post<Quotation>(`${BASE}/${id}/duplicate`).then((r) => r.data),
  createRevision: (id: number) => api.post<Quotation>(`${BASE}/${id}/revise`).then((r) => r.data),
  getRevisionFamily: (id: number) => api.get<Quotation[]>(`${BASE}/${id}/revisions`).then((r) => r.data),

  /** The customer link (/q/{token}) sent by "Share Quote", remembering the PDF sent with it. */
  share: (id: number, pdfUrl?: string) =>
    api.post<QuoteShareState>(`${BASE}/${id}/share`, { pdfUrl }).then((r) => r.data),
  /** Log one send of the customer link on the lead/project timeline (best effort). */
  logShare: (id: number, channel: "COPY" | "WHATSAPP" | "SMS" | "EMAIL" | "NATIVE", invoiceId?: number) =>
    api.post(`${BASE}/${id}/share/log`, { channel, invoiceId }).then(() => undefined),
  /** Current state of the customer link (token may be empty when it was never made). */
  getShare: (id: number) => api.get<QuoteShareState>(`${BASE}/${id}/share`).then((r) => r.data),
  regenerateShare: (id: number) => api.post<QuoteShareState>(`${BASE}/${id}/share/regenerate`).then((r) => r.data),
  setShareEnabled: (id: number, enabled: boolean) =>
    api.put<QuoteShareState>(`${BASE}/${id}/share`, { enabled }).then((r) => r.data),

  updateApprovalStatus: (id: number, status: string) =>
    api.put<Quotation>(`${BASE}/${id}/approval?status=${encodeURIComponent(status)}`).then((r) => r.data),

  /** Customer's final scope: these items approved, every other item dropped, quotation approved. */
  customerApproval: (id: number, itemIds: number[]) =>
    api.post<Quotation>(`${BASE}/${id}/customer-approval`, { itemIds }).then((r) => r.data),

  // Item-level approval (drives partial execution)
  approveItems: (id: number, itemIds: number[]) =>
    api.post<Quotation>(`${BASE}/${id}/approve-items`, { itemIds }).then((r) => r.data),
  rejectItems: (id: number, itemIds: number[]) =>
    api.post<Quotation>(`${BASE}/${id}/reject-items`, { itemIds }).then((r) => r.data),

  reserveInventory: (id: number) => api.post(`${BASE}/${id}/reserve-inventory`),
  releaseInventory: (id: number) => api.post(`${BASE}/${id}/release-inventory`),

  convertToProject: (id: number, splitBy?: 'NONE' | 'FLOOR', advance?: { advanceAmount?: string; advancePaymentMethod?: string }) =>
    api.post<EntityRef[]>(`${BASE}/${id}/convert-to-project${splitBy ? `?splitBy=${splitBy}` : ''}`, advance || {}).then((r) => r.data),

  saveSignature: (id: number, signature: string) =>
    api.put<Quotation>(`${BASE}/${id}/sign`, { signature }).then((r) => r.data),
};

export const boqQuotationApi = {
  generateFromBoq: (boqId: number, payload: { mode: string; itemIds?: number[]; budgetCap?: number }) =>
    api.post<Quotation>(`/boq/${boqId}/generate-quotation`, payload).then((r) => r.data),
  getBoq: (boqId: number) => api.get<Boq>(`/boq/${boqId}`).then((r) => r.data),
};

export interface QuoteShareState {
  shareToken: string;
  shareEnabled: boolean;
  sharePdfUrl?: string | null;
  sharedAt?: string | null;
  customerAcceptedAt?: string | null;
  customerAcceptedName?: string | null;
  customerResponse?: string | null;
  customerResponseAt?: string | null;
  customerResponseName?: string | null;
  customerResponseNote?: string | null;
  /** Signed-in staff member (for the message signature); only on POST /share. */
  staffName?: string | null;
}

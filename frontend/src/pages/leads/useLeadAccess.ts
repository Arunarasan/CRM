import { useEffect, useState } from "react";
import api from "@/lib/api";
import { useAuth } from "@/hooks/useAuth";

export type LeadAccess = { edit: boolean; delete: boolean; convert: boolean; team: boolean; close: boolean };
const NONE: LeadAccess = { edit: false, delete: false, convert: false, team: false, close: false };
const ALL: LeadAccess = { edit: true, delete: true, convert: true, team: true, close: true };

/** What the signed-in user may do on a lead: everything for admins, what was granted for employees. */
export function useLeadAccess(leadId?: string | number | null): LeadAccess {
  const { isAdmin } = useAuth();
  const [access, setAccess] = useState<LeadAccess>(NONE);
  useEffect(() => {
    if (isAdmin || !leadId) return;
    let alive = true;
    api.get(`/leads/${leadId}/my-access`).then((r) => { if (alive) setAccess(r.data); }).catch(() => {});
    return () => { alive = false; };
  }, [isAdmin, leadId]);
  return isAdmin ? ALL : access;
}

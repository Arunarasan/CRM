import UnifiedTimeline from "@/components/timeline/UnifiedTimeline";

/**
 * Lead → Timeline: the unified lead → project history (lead changes, notes, documents, measurements,
 * quotations, customer approvals, payments, and the project's events once converted), each with its time.
 */
export default function TimelineTab({ leadId }: { leadId: string }) {
  return <UnifiedTimeline leadId={leadId} />;
}

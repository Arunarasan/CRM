import { useState } from "react";
import { Check, Copy, Mail, MessageCircle, MessageSquareText, Share2 } from "lucide-react";
import { toast } from "@/components/ui/toast";

/**
 * Share options for a customer link (quote link today): Copy · WhatsApp · SMS · Email · the device's
 * share sheet (only where the browser has one). WhatsApp / SMS / Email open pre-filled with `message`
 * (which should already contain the link) and the customer's number / email when known.
 * `onShared(channel)` fires after each one — used to log the send on the timeline.
 */
export type ShareChannel = "COPY" | "WHATSAPP" | "SMS" | "EMAIL" | "NATIVE";

/** wa.me / sms want digits with the country code; a plain 10-digit number is taken as Indian. */
export function phoneDigits(phone?: string | null) {
  const d = String(phone || "").replace(/\D/g, "").replace(/^0+/, "");
  return d.length === 10 ? `91${d}` : d;
}

export default function LinkShareOptions({
  link, message, phone, email, subject, disabled, showCopy = true, onShared, className = "",
}: {
  link: string;
  /** Short message including the link; WhatsApp bold markers (*) are stripped for SMS / email. */
  message: string;
  phone?: string | null;
  email?: string | null;
  subject?: string;
  disabled?: boolean;
  showCopy?: boolean;
  onShared?: (channel: ShareChannel) => void;
  className?: string;
}) {
  const [copied, setCopied] = useState(false);
  const plain = message.replace(/\*/g, "");
  const digits = phoneDigits(phone);
  const canNative = typeof navigator !== "undefined" && typeof navigator.share === "function";

  const copy = async () => {
    try {
      await navigator.clipboard.writeText(link);
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
      toast.success("Link copied");
      onShared?.("COPY");
    } catch { toast.error("Could not copy — select the link and copy it."); }
  };
  const whatsApp = () => {
    window.open(`https://wa.me/${digits}?text=${encodeURIComponent(message)}`, "_blank", "noopener");
    onShared?.("WHATSAPP");
  };
  const sms = () => {
    window.location.href = `sms:${digits ? `+${digits}` : ""}?body=${encodeURIComponent(plain)}`;
    onShared?.("SMS");
  };
  const mail = () => {
    window.location.href = `mailto:${encodeURIComponent(email || "")}?subject=${encodeURIComponent(subject || "")}&body=${encodeURIComponent(plain)}`;
    onShared?.("EMAIL");
  };
  const native = async () => {
    try {
      await navigator.share({ title: subject, text: plain });
      onShared?.("NATIVE");
    } catch (e: any) {
      if (e?.name !== "AbortError") toast.error("Could not open sharing — use another option.");
    }
  };

  const btn = "inline-flex h-8 items-center gap-1.5 rounded-md border bg-background px-2.5 text-xs font-medium hover:bg-muted disabled:pointer-events-none disabled:opacity-50";
  return (
    <div className={`flex flex-wrap items-center gap-1.5 ${className}`} role="group" aria-label="Share link">
      {showCopy && (
        <button type="button" className={btn} onClick={copy} disabled={disabled}>
          {copied ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />} Copy link
        </button>
      )}
      <button type="button" className={btn} onClick={whatsApp} disabled={disabled}
        title={digits ? `WhatsApp to +${digits}` : "Pick the chat in WhatsApp"}>
        <MessageCircle className="h-3.5 w-3.5 text-[#1F7A4D]" /> WhatsApp
      </button>
      <button type="button" className={btn} onClick={sms} disabled={disabled}
        title={digits ? `SMS to +${digits}` : "Pick the number in your messages app"}>
        <MessageSquareText className="h-3.5 w-3.5" /> SMS
      </button>
      <button type="button" className={btn} onClick={mail} disabled={disabled}
        title={email ? `Email ${email}` : "Pick the address in your email app"}>
        <Mail className="h-3.5 w-3.5" /> Email
      </button>
      {canNative && (
        <button type="button" className={btn} onClick={native} disabled={disabled}>
          <Share2 className="h-3.5 w-3.5" /> Share…
        </button>
      )}
    </div>
  );
}
